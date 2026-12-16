package mayorSystem.data.store

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import mayorSystem.MayorPlugin
import mayorSystem.config.TiePolicy
import mayorSystem.data.ApplyBan
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.CustomPerkRequest
import mayorSystem.data.RequestStatus
import mayorSystem.util.LeaderboardLimits
import java.sql.Connection
import java.sql.PreparedStatement
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.random.Random

sealed class JdbcMayorStore(
    protected val plugin: MayorPlugin,
    private val backendName: String
) : StoreBackend, WarmupStore {
    final override val id: String = backendName.lowercase()

    protected abstract val asyncWrites: Boolean
    protected abstract val strictWrites: Boolean
    protected abstract val winnerUpsert: String
    protected abstract val voteUpsert: String
    protected abstract val fakeVoteUpsert: String
    protected abstract val applyBanUpsert: String
    protected abstract val flagsUpsert: String
    protected abstract val candidateUpsert: String

    private val gson = Gson()
    private val listType = object : TypeToken<List<String>>() {}.type

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MayorStore-$backendName").apply { isDaemon = true }
    }
    private val stateLock = ReentrantReadWriteLock()
    private val mutationLock = ReentrantLock()
    private val writeLock = ReentrantLock()

    @Volatile
    final override var healthy = true
        private set

    private val winners = ConcurrentHashMap<Int, UUID>()
    private val winnerNames = ConcurrentHashMap<Int, String>()
    private val termFlags = ConcurrentHashMap<Int, TermFlags>()
    private val candidatesByTerm = ConcurrentHashMap<Int, ConcurrentHashMap<UUID, CandidateRecord>>()
    private val votesByTerm = ConcurrentHashMap<Int, ConcurrentHashMap<UUID, UUID>>()
    private val voteCountsByTerm = ConcurrentHashMap<Int, ConcurrentHashMap<UUID, Int>>()
    private val fakeVotesByTerm = ConcurrentHashMap<Int, ConcurrentHashMap<UUID, Int>>()
    private val requestsByTerm = ConcurrentHashMap<Int, ConcurrentHashMap<Int, RequestRecord>>()
    private val requestNextId = ConcurrentHashMap<Int, AtomicInteger>()
    private val applyBans = ConcurrentHashMap<UUID, ApplyBan>()
    private val everMayors: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    private data class Ranking(
        val term: Int,
        val includeRemoved: Boolean,
        val entries: List<Pair<CandidateEntry, Int>>
    )

    @Volatile
    private var ranking: Ranking? = null
    private val initialized = AtomicBoolean(false)
    private val writes = StoreWrites(id)
    override fun writeStats() = writes.snapshot()

    protected abstract fun openDatabase()
    protected abstract fun closeDatabase()
    protected abstract fun withConnection(action: (Connection) -> Unit)

    final override fun load() = mutationLock.withLock {
        check(!executor.isShutdown) { "Cannot reopen a closed store" }
        if (initialized.get()) return@withLock
        openDatabase()
        initialized.set(true)
    }

    final override fun shutdown() = mutationLock.withLock {
        initialized.set(false)
        executor.shutdown()
        while (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            plugin.logger.warning("[MayorStore] Waiting for $backendName writes to finish")
        }
        writeLock.withLock { closeDatabase() }
    }

    override fun hasEverBeenMayor(uuid: UUID): Boolean = readState { everMayors.contains(uuid) }

    // ------------------------------------------------------------------------
    // Winner
    // ------------------------------------------------------------------------

    override fun winner(termIndex: Int): UUID? = readState { winners[termIndex] }

    override fun winnerName(termIndex: Int): String? = readState { winnerNames[termIndex] }

    override fun highestWinnerTermOrNull(): Int? = readState { winners.keys.maxOrNull() }

    override fun setWinner(termIndex: Int, uuid: UUID, lastKnownName: String) = writeState {
        recordWinner(termIndex, uuid, lastKnownName)
        enqueueWrite { saveWinner(it, termIndex, uuid, lastKnownName) }
    }

    override fun commitWinner(termIndex: Int, uuid: UUID, lastKnownName: String) = mutationLock.withLock {
        commitWrite { saveWinner(it, termIndex, uuid, lastKnownName) }
        stateLock.write { recordWinner(termIndex, uuid, lastKnownName) }
    }

    private fun recordWinner(term: Int, uuid: UUID, name: String) {
        winners[term] = uuid
        winnerNames[term] = name
        everMayors.add(uuid)
    }

    private fun saveWinner(connection: Connection, term: Int, uuid: UUID, name: String) {
        connection.prepareStatement(winnerUpsert).use {
            it.setInt(1, term)
            it.setString(2, uuid.toString())
            it.setString(3, name)
            it.executeUpdate()
        }
    }

    private fun commitWrite(action: (Connection) -> Unit) {
        check(healthy && initialized.get() && !executor.isShutdown) { "Store is unavailable" }
        val persist = writes.track(queued = asyncWrites && !strictWrites) {
            writeLock.withLock {
                check(healthy) { "Store needs a reload" }
                var committed = false
                try {
                    withConnection { connection ->
                        runInTransaction(connection, onCommit = { committed = true }) {
                            action(connection)
                        }
                    }
                } catch (failure: Throwable) {
                    if (!committed) throw failure
                    plugin.logger.warning("Transaction committed but $backendName connection cleanup failed")
                }
            }
        }
        if (asyncWrites && !strictWrites) {
            CompletableFuture.supplyAsync({ runCatching(persist) }, executor).join().getOrThrow()
        } else {
            persist()
        }
    }

    override fun clearWinner(termIndex: Int) = writeState {
        winners.remove(termIndex)
        winnerNames.remove(termIndex)
        enqueueWrite { c ->
            c.prepareStatement(
                "UPDATE terms SET winner_uuid=NULL, winner_name=NULL WHERE term=?"
            ).use {
                it.setInt(1, termIndex)
                it.executeUpdate()
            }
        }
    }

    // ------------------------------------------------------------------------
    // Term flags
    // ------------------------------------------------------------------------

    override fun electionOpenAnnounced(termIndex: Int): Boolean = readState {
        termFlags[termIndex]?.electionOpenAnnounced ?: false
    }

    override fun setElectionOpenAnnounced(termIndex: Int, value: Boolean) = writeState {
        val flags = termFlags.computeIfAbsent(termIndex) { TermFlags() }
        flags.electionOpenAnnounced = value
        upsertFlags(termIndex, flags)
    }

    override fun mayorElectedAnnounced(termIndex: Int): Boolean = readState {
        termFlags[termIndex]?.mayorElectedAnnounced ?: false
    }

    override fun setMayorElectedAnnounced(termIndex: Int, value: Boolean) = writeState {
        val flags = termFlags.computeIfAbsent(termIndex) { TermFlags() }
        flags.mayorElectedAnnounced = value
        upsertFlags(termIndex, flags)
    }

    // ------------------------------------------------------------------------
    // Candidates
    // ------------------------------------------------------------------------

    override fun candidates(termIndex: Int, includeRemoved: Boolean): List<CandidateEntry> = readState {
        val map = candidatesByTerm[termIndex] ?: return@readState emptyList()
        map.values
            .map { CandidateEntry(it.uuid, it.name, it.status) }
            .filter { includeRemoved || it.status != CandidateStatus.REMOVED }
    }

    override fun hasActiveCandidate(termIndex: Int, excluding: UUID?): Boolean = readState {
        candidatesByTerm[termIndex]?.values?.any { it.status == CandidateStatus.ACTIVE && it.uuid != excluding } == true
    }

    override fun isCandidate(termIndex: Int, uuid: UUID): Boolean = readState {
        candidatesByTerm[termIndex]?.containsKey(uuid) == true
    }

    override fun setCandidate(termIndex: Int, uuid: UUID, name: String) = writeState {
        val records = candidatesByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }
        val record = activeRecord(records[uuid], uuid, name)
        records[uuid] = record
        upsertCandidate(termIndex, record)
    }

    private fun activeRecord(previous: CandidateRecord?, id: UUID, name: String) = CandidateRecord(
        uuid = id,
        name = name,
        status = CandidateStatus.ACTIVE,
        appliedAt = previous?.appliedAt ?: Instant.now(),
        bio = previous?.bio?.ifBlank { "" }.orEmpty(),
        perksLocked = previous?.perksLocked ?: false,
        stepdown = false,
        perks = previous?.perks ?: mutableSetOf()
    )

    override fun registerCandidate(
        term: Int, uuid: UUID, name: String, perks: Set<String>, mode: RegistrationMode
    ) = mutationLock.withLock {
        check(healthy && initialized.get() && !executor.isShutdown) { "Registration requires an active store" }
        val previous = candidatesByTerm[term]?.get(uuid)
        when (mode) {
            RegistrationMode.NEW -> check(previous == null) { "Candidate already registered" }
            RegistrationMode.REAPPLY -> check(previous?.status == CandidateStatus.REMOVED && previous.stepdown)
            RegistrationMode.FORCE -> Unit
        }
        val next = activeRecord(previous, uuid, name).copy(perksLocked = true, perks = perks.toMutableSet())
        commitWrite { connection ->
            upsertCandidateDb(connection, term, next)
            replacePerks(connection, term, uuid, next.perks)
        }
        stateLock.write {
            candidatesByTerm.computeIfAbsent(term) { ConcurrentHashMap() }[uuid] = next
            ranking = null
        }
    }

    override fun candidateBio(termIndex: Int, candidate: UUID): String = readState {
        candidatesByTerm[termIndex]?.get(candidate)?.bio ?: ""
    }

    override fun setCandidateBio(termIndex: Int, candidate: UUID, bio: String) = writeState {
        val rec = candidatesByTerm[termIndex]?.get(candidate) ?: return@writeState
        if (rec.status == CandidateStatus.REMOVED) return@writeState
        rec.bio = bio
        upsertCandidate(termIndex, rec)
    }

    override fun candidateAppliedAt(termIndex: Int, candidate: UUID): Instant? = readState {
        candidatesByTerm[termIndex]?.get(candidate)?.appliedAt
    }

    override fun setCandidateStatus(termIndex: Int, uuid: UUID, status: CandidateStatus) = writeState {
        val rec = candidatesByTerm[termIndex]?.get(uuid) ?: return@writeState
        rec.status = status
        rec.stepdown = false

        if (status == CandidateStatus.REMOVED) {
            removeVotesForCandidate(termIndex, uuid)
        }
        val snapshot = rec.copy()
        enqueueWrite { c ->
            runInTransaction(c) {
                upsertCandidateDb(c, termIndex, snapshot)
                if (status == CandidateStatus.REMOVED) {
                    c.prepareStatement("DELETE FROM votes WHERE term=? AND candidate_uuid=?").use {
                        it.setInt(1, termIndex)
                        it.setString(2, uuid.toString())
                        it.executeUpdate()
                    }
                }
            }
        }
    }

    override fun setCandidateStepdown(termIndex: Int, uuid: UUID) = writeState {
        val rec = candidatesByTerm[termIndex]?.get(uuid) ?: return@writeState
        rec.status = CandidateStatus.REMOVED
        rec.stepdown = true
        removeVotesForCandidate(termIndex, uuid)
        val snapshot = rec.copy()
        enqueueWrite { c ->
            runInTransaction(c) {
                upsertCandidateDb(c, termIndex, snapshot)
                c.prepareStatement("DELETE FROM votes WHERE term=? AND candidate_uuid=?").use {
                    it.setInt(1, termIndex)
                    it.setString(2, uuid.toString())
                    it.executeUpdate()
                }
            }
        }
    }

    override fun candidateSteppedDown(termIndex: Int, uuid: UUID): Boolean = readState {
        candidatesByTerm[termIndex]?.get(uuid)?.stepdown ?: false
    }

    override fun isPerksLocked(termIndex: Int, candidate: UUID): Boolean = readState {
        candidatesByTerm[termIndex]?.get(candidate)?.perksLocked ?: false
    }

    override fun setPerksLocked(termIndex: Int, candidate: UUID, locked: Boolean) = writeState {
        val rec = candidatesByTerm[termIndex]?.get(candidate) ?: return@writeState
        rec.perksLocked = locked
        upsertCandidate(termIndex, rec)
    }

    // ------------------------------------------------------------------------
    // Voting
    // ------------------------------------------------------------------------

    override fun hasVoted(termIndex: Int, voter: UUID): Boolean = readState {
        votesByTerm[termIndex]?.containsKey(voter) == true
    }

    override fun votedFor(termIndex: Int, voter: UUID): UUID? = readState {
        votesByTerm[termIndex]?.get(voter)
    }

    override fun vote(termIndex: Int, voter: UUID, candidate: UUID) = writeState {
        val votes = votesByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }
        val counts = voteCountsByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }
        val prev = votes[voter]
        if (prev == candidate) {
            return@writeState
        }

        votes[voter] = candidate
        if (prev != null && prev != candidate) {
            val next = (counts[prev] ?: 1) - 1
            if (next <= 0) {
                counts.remove(prev)
            } else {
                counts[prev] = next
            }
        }
        counts[candidate] = (counts[candidate] ?: 0) + 1

        enqueueWrite { c ->
            c.prepareStatement(voteUpsert).use {
                it.setInt(1, termIndex)
                it.setString(2, voter.toString())
                it.setString(3, candidate.toString())
                it.executeUpdate()
            }
        }
    }

    override fun realVoteCounts(termIndex: Int): Map<UUID, Int> = readState {
        voteCountsByTerm[termIndex]?.toMap() ?: emptyMap()
    }

    override fun fakeVoteAdjustments(termIndex: Int): Map<UUID, Int> = readState {
        fakeVotesByTerm[termIndex]?.toMap() ?: emptyMap()
    }

    override fun fakeVoteAdjustment(termIndex: Int, candidate: UUID): Int = readState {
        fakeVotesByTerm[termIndex]?.get(candidate) ?: 0
    }

    override fun setFakeVoteAdjustment(termIndex: Int, candidate: UUID, amount: Int) = writeState {
        val fake = fakeVotesByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }
        if (amount == 0) {
            fake.remove(candidate)
        } else {
            fake[candidate] = amount
        }

        enqueueWrite { c ->
            if (amount == 0) {
                c.prepareStatement("DELETE FROM fake_votes WHERE term=? AND candidate_uuid=?").use {
                    it.setInt(1, termIndex)
                    it.setString(2, candidate.toString())
                    it.executeUpdate()
                }
            } else {
                c.prepareStatement(fakeVoteUpsert).use {
                    it.setInt(1, termIndex)
                    it.setString(2, candidate.toString())
                    it.setInt(3, amount)
                    it.executeUpdate()
                }
            }
        }
    }

    override fun voteCounts(termIndex: Int): Map<UUID, Int> = readState {
        combinedVoteCounts(termIndex)
    }

    override fun pickWinner(
        termIndex: Int,
        tiePolicy: TiePolicy,
        incumbent: UUID?,
        seededRngSeed: Long,
        logDecision: ((String) -> Unit)?
    ): CandidateEntry? = readState {
        val eligible = candidatesByTerm[termIndex]?.values
            ?.map { CandidateEntry(it.uuid, it.name, it.status) }
            ?.filter { it.status == CandidateStatus.ACTIVE }
            ?: emptyList()

        if (eligible.isEmpty()) return@readState null

        val counts = combinedVoteCounts(termIndex)
        val max = eligible.maxOf { counts[it.uuid] ?: 0 }

        if (max <= 0) {
            return@readState resolveTie(
                termIndex = termIndex,
                candidates = eligible,
                tiePolicy = tiePolicy,
                incumbent = incumbent,
                seededRngSeed = seededRngSeed,
                logDecision = logDecision,
                reason = "no votes"
            )
        }

        val top = eligible.filter { (counts[it.uuid] ?: 0) == max }
        if (top.size == 1) return@readState top.first()

        resolveTie(
            termIndex = termIndex,
            candidates = top,
            tiePolicy = tiePolicy,
            incumbent = incumbent,
            seededRngSeed = seededRngSeed,
            logDecision = logDecision,
            reason = "tied top votes=$max"
        )
    }

    private fun resolveTie(
        termIndex: Int,
        candidates: List<CandidateEntry>,
        tiePolicy: TiePolicy,
        incumbent: UUID?,
        seededRngSeed: Long,
        logDecision: ((String) -> Unit)?,
        reason: String
    ): CandidateEntry {
        val names = candidates.joinToString { it.lastKnownName }

        fun fallbackAlphabetical(): CandidateEntry =
            candidates.minBy { it.lastKnownName.lowercase() }

        val chosen: CandidateEntry = when (tiePolicy) {
            TiePolicy.ALPHABETICAL -> fallbackAlphabetical()

            TiePolicy.INCUMBENT -> {
                val inc = incumbent?.let { id -> candidates.firstOrNull { it.uuid == id } }
                inc ?: fallbackAlphabetical()
            }

            TiePolicy.EARLIEST_APPLICATION -> {
                val withTimes = candidates.map { it to (candidateAppliedAt(termIndex, it.uuid) ?: Instant.EPOCH) }
                withTimes
                    .sortedWith(compareBy<Pair<CandidateEntry, Instant>> { it.second }
                        .thenBy { it.first.lastKnownName.lowercase() })
                    .first().first
            }

            TiePolicy.SEEDED_RANDOM -> {
                val rng = Random(seededRngSeed)
                val stable = candidates.sortedBy { it.uuid.toString() }
                stable[rng.nextInt(stable.size)]
            }
        }

        logDecision?.invoke(
            "Tie resolved for electionTerm=$termIndex ($reason). Candidates=[$names], policy=$tiePolicy -> chosen=${chosen.lastKnownName}"
        )
        return chosen
    }

    override fun topCandidates(term: Int, limit: Int, includeRemoved: Boolean): List<Pair<CandidateEntry, Int>> = readState {
        val cached = ranking
        if (cached != null && cached.term == term && cached.includeRemoved == includeRemoved &&
            limit <= LeaderboardLimits.MAX_ENTRIES
        ) return@readState cached.entries.take(limit)

        val votes = combinedVoteCounts(term)
        val entries = candidatesByTerm[term]?.values.orEmpty()
            .asSequence()
            .filter { includeRemoved || it.status != CandidateStatus.REMOVED }
            .map { CandidateEntry(it.uuid, it.name, it.status) to (votes[it.uuid] ?: 0) }
            .sortedWith(compareByDescending<Pair<CandidateEntry, Int>> { it.second }
                .thenBy { it.first.lastKnownName.lowercase() })
            .take(maxOf(LeaderboardLimits.MAX_ENTRIES, limit))
            .toList()
        ranking = Ranking(term, includeRemoved, entries.take(LeaderboardLimits.MAX_ENTRIES))
        entries.take(limit)
    }

    // ------------------------------------------------------------------------
    // Candidate perks
    // ------------------------------------------------------------------------

    override fun chosenPerks(termIndex: Int, candidate: UUID): Set<String> = readState {
        candidatesByTerm[termIndex]?.get(candidate)?.perks?.toSet() ?: emptySet()
    }

    override fun setChosenPerks(termIndex: Int, candidate: UUID, perks: Set<String>) = writeState {
        val rec = candidatesByTerm[termIndex]?.get(candidate) ?: return@writeState
        val selected = perks.toSet()
        enqueueWrite { c -> runInTransaction(c) { replacePerks(c, termIndex, candidate, selected) } }
        rec.perks.clear()
        rec.perks.addAll(selected)
    }

    private fun replacePerks(c: Connection, termIndex: Int, candidate: UUID, perks: Set<String>) {
        c.prepareStatement("DELETE FROM candidate_perks WHERE term=? AND uuid=?").use {
            it.setInt(1, termIndex)
            it.setString(2, candidate.toString())
            it.executeUpdate()
        }
        c.prepareStatement("INSERT INTO candidate_perks(term, uuid, perk_id) VALUES(?,?,?)").use { ps ->
            for (perk in perks) {
                ps.setInt(1, termIndex)
                ps.setString(2, candidate.toString())
                ps.setString(3, perk)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    // ------------------------------------------------------------------------
    // Custom perk requests
    // ------------------------------------------------------------------------

    override fun addRequest(termIndex: Int, candidate: UUID, title: String, description: String): Int = writeState {
        addRequestLocked(termIndex, candidate, title, description)
    }

    override fun addRequestIfUnderLimit(
        termIndex: Int,
        candidate: UUID,
        title: String,
        description: String,
        limit: Int
    ): Int? = writeState {
        if (limit > 0 && requestCountForCandidateLocked(termIndex, candidate) >= limit) return@writeState null
        addRequestLocked(termIndex, candidate, title, description)
    }

    private fun addRequestLocked(termIndex: Int, candidate: UUID, title: String, description: String): Int {
        val next = requestNextId.computeIfAbsent(termIndex) { AtomicInteger(1) }
        val id = next.getAndIncrement()
        val record = RequestRecord(
            id = id,
            candidate = candidate,
            title = title,
            description = description,
            status = RequestStatus.PENDING,
            createdAt = OffsetDateTime.now(),
            onStart = emptyList(),
            onEnd = emptyList()
        )
        requestsByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }[id] = record.copy()
        enqueueWrite { c ->
            c.prepareStatement(
                "INSERT INTO requests(term,id,candidate_uuid,title,description,status,created_at,on_start,on_end) " +
                    "VALUES(?,?,?,?,?,?,?,?,?)"
            ).use {
                bindRequest(it, termIndex, record)
                it.executeUpdate()
            }
        }
        return id
    }

    override fun listRequests(termIndex: Int, status: RequestStatus?): List<CustomPerkRequest> = readState {
        val map = requestsByTerm[termIndex] ?: return@readState emptyList()
        map.values
            .filter { status == null || it.status == status }
            .sortedBy { it.id }
            .map { it.toPublic() }
    }

    override fun requestById(termIndex: Int, requestId: Int): CustomPerkRequest? = readState {
        val rec = requestsByTerm[termIndex]?.get(requestId) ?: return@readState null
        rec.toPublic()
    }

    override fun listRequestsForCandidate(termIndex: Int, candidate: UUID, status: RequestStatus?): List<CustomPerkRequest> = readState {
        val map = requestsByTerm[termIndex] ?: return@readState emptyList()
        map.values
            .filter { it.candidate == candidate && (status == null || it.status == status) }
            .sortedBy { it.id }
            .map { it.toPublic() }
    }

    override fun setRequestStatus(termIndex: Int, requestId: Int, status: RequestStatus) = writeState {
        val record = requestsByTerm[termIndex]?.get(requestId) ?: return@writeState
        record.status = status
        val candidate = record.candidate
        val customId = "custom:$requestId"
        val removedCustomPerk = status != RequestStatus.APPROVED &&
            candidatesByTerm[termIndex]?.get(candidate)?.perks?.remove(customId) == true
        enqueueWrite { c ->
            runInTransaction(c) {
                if (removedCustomPerk) {
                    c.prepareStatement("DELETE FROM candidate_perks WHERE term=? AND uuid=? AND perk_id=?").use {
                        it.setInt(1, termIndex)
                        it.setString(2, candidate.toString())
                        it.setString(3, customId)
                        it.executeUpdate()
                    }
                }
                c.prepareStatement(
                    "UPDATE requests SET status=? WHERE term=? AND id=?"
                ).use {
                    it.setString(1, status.name)
                    it.setInt(2, termIndex)
                    it.setInt(3, requestId)
                    it.executeUpdate()
                }
            }
        }
    }

    override fun setRequestCommands(termIndex: Int, requestId: Int, onStart: List<String>, onEnd: List<String>) = writeState {
        val record = requestsByTerm[termIndex]?.get(requestId) ?: return@writeState
        val startCommands = onStart.toList()
        val endCommands = onEnd.toList()
        record.onStart = startCommands
        record.onEnd = endCommands
        enqueueWrite { c ->
            c.prepareStatement(
                "UPDATE requests SET on_start=?, on_end=? WHERE term=? AND id=?"
            ).use {
                it.setString(1, gson.toJson(startCommands))
                it.setString(2, gson.toJson(endCommands))
                it.setInt(3, termIndex)
                it.setInt(4, requestId)
                it.executeUpdate()
            }
        }
    }

    override fun requestCountForCandidate(term: Int, candidate: UUID): Int = readState {
        requestCountForCandidateLocked(term, candidate)
    }

    private fun requestCountForCandidateLocked(term: Int, candidate: UUID): Int {
        return requestsByTerm[term]?.values?.count { it.candidate == candidate } ?: 0
    }

    override fun removeRequests(termIndex: Int, requestIds: Set<Int>) = writeState {
        if (requestIds.isEmpty()) return@writeState
        val map = requestsByTerm[termIndex] ?: return@writeState
        for (id in requestIds) {
            map.remove(id)
        }
        val ids = requestIds.toList()
        val placeholders = ids.joinToString(",") { "?" }
        enqueueWrite { c ->
            c.prepareStatement("DELETE FROM requests WHERE term=? AND id IN ($placeholders)").use { ps ->
                ps.setInt(1, termIndex)
                var idx = 2
                for (id in ids) {
                    ps.setInt(idx++, id)
                }
                ps.executeUpdate()
            }
        }
    }

    override fun clearRequests(termIndex: Int) = writeState {
        requestsByTerm[termIndex]?.clear()
        requestNextId[termIndex]?.set(1)
        enqueueWrite { c ->
            c.prepareStatement("DELETE FROM requests WHERE term=?").use {
                it.setInt(1, termIndex)
                it.executeUpdate()
            }
        }
    }

    override fun clearUnapprovedRequests(termIndex: Int) = writeState {
        val map = requestsByTerm[termIndex] ?: return@writeState
        val toRemove = map.values.filter { it.status != RequestStatus.APPROVED }.map { it.id }
        for (id in toRemove) {
            map.remove(id)
        }
        enqueueWrite { c ->
            c.prepareStatement("DELETE FROM requests WHERE term=? AND status<>?").use {
                it.setInt(1, termIndex)
                it.setString(2, RequestStatus.APPROVED.name)
                it.executeUpdate()
            }
        }
    }

    // ------------------------------------------------------------------------
    // Apply bans (global)
    // ------------------------------------------------------------------------

    override fun activeApplyBan(uuid: UUID): ApplyBan? {
        val ban = readState { applyBans[uuid] } ?: return null
        if (ban.isActiveAt(OffsetDateTime.now())) return ban
        if (!mutationLock.tryLock()) return null
        return try {
            writeState {
                if (applyBans[uuid] === ban) removeApplyBan(uuid)
                applyBans[uuid]
            }
        } finally {
            mutationLock.unlock()
        }
    }

    override fun peekActiveApplyBan(uuid: UUID, now: OffsetDateTime): ApplyBan? = readState {
        applyBans[uuid]?.takeIf { it.isActiveAt(now) }
    }

    private fun ApplyBan.isActiveAt(now: OffsetDateTime): Boolean =
        permanent || until == null || now.isBefore(until)

    override fun setApplyBanPermanent(uuid: UUID, lastKnownName: String) =
        setApplyBan(uuid, lastKnownName, null)

    override fun setApplyBanTemp(uuid: UUID, lastKnownName: String, until: OffsetDateTime) =
        setApplyBan(uuid, lastKnownName, until)

    private fun setApplyBan(uuid: UUID, lastKnownName: String, until: OffsetDateTime?) = writeState {
        val ban = ApplyBan(uuid, lastKnownName, permanent = until == null, until = until, createdAt = OffsetDateTime.now())
        applyBans[uuid] = ban
        enqueueWrite { c ->
            c.prepareStatement(applyBanUpsert).use {
                it.setString(1, uuid.toString())
                it.setString(2, lastKnownName)
                it.setInt(3, if (ban.permanent) 1 else 0)
                it.setString(4, until?.toString())
                it.setString(5, ban.createdAt.toString())
                it.executeUpdate()
            }
        }
    }

    override fun clearApplyBan(uuid: UUID) = writeState { removeApplyBan(uuid) }

    private fun removeApplyBan(uuid: UUID) {
        applyBans.remove(uuid)
        enqueueWrite { c ->
            c.prepareStatement("DELETE FROM apply_bans WHERE uuid=?").use {
                it.setString(1, uuid.toString())
                it.executeUpdate()
            }
        }
    }

    override fun listApplyBans(): List<ApplyBan> = readState {
        applyBans.values.sortedBy { it.lastKnownName.lowercase() }
    }

    override fun resetTermData() = writeState {
        winners.clear()
        winnerNames.clear()
        termFlags.clear()
        candidatesByTerm.clear()
        votesByTerm.clear()
        voteCountsByTerm.clear()
        fakeVotesByTerm.clear()
        requestsByTerm.clear()
        requestNextId.clear()
        everMayors.clear()
        enqueueWrite { c ->
            runInTransaction(c) {
                c.prepareStatement("DELETE FROM terms").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM term_flags").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM candidates").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM candidate_perks").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM votes").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM fake_votes").use { it.executeUpdate() }
                c.prepareStatement("DELETE FROM requests").use { it.executeUpdate() }
            }
        }
    }

    // ------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------

    private inline fun <T> readState(block: () -> T): T = stateLock.read { block() }

    private inline fun <T> writeState(block: () -> T): T = mutationLock.withLock {
        check(healthy && initialized.get()) { "Store is unavailable" }
        stateLock.write {
            ranking = null
            block()
        }
    }

    override fun candidateEntry(termIndex: Int, uuid: UUID): CandidateEntry? {
        return readState {
            val rec = candidatesByTerm[termIndex]?.get(uuid) ?: return@readState null
            CandidateEntry(uuid = rec.uuid, lastKnownName = rec.name, status = rec.status)
        }
    }

    private fun enqueueWrite(action: (Connection) -> Unit) {
        val queued = asyncWrites && !strictWrites
        val write = writes.track(queued) {
            writeLock.withLock {
                check(healthy) { "Store needs a reload" }
                withConnection(action)
            }
        }
        if (!queued) return write()
        executor.execute {
            try {
                write()
            } catch (failure: Exception) {
                healthy = false
                plugin.logger.severe("[MayorStore] $backendName queued write failed (${failure.javaClass.simpleName}). Check storage and reload.")
            }
        }
    }

    protected fun loadAll(c: Connection) = stateLock.write {
        ranking = null
        c.createStatement().use { st ->
            st.executeQuery("SELECT term, winner_uuid, winner_name FROM terms").use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val winner = rs.getString("winner_uuid")
                    val name = rs.getString("winner_name")
                    if (winner != null) {
                        runCatching { UUID.fromString(winner) }.getOrNull()?.let {
                            winners[term] = it
                            everMayors.add(it)
                        }
                    }
                    if (name != null) winnerNames[term] = name
                }
            }
            st.executeQuery("SELECT term, election_open_announced, mayor_elected_announced FROM term_flags").use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    termFlags[term] = TermFlags(
                        electionOpenAnnounced = rs.getInt("election_open_announced") != 0,
                        mayorElectedAnnounced = rs.getInt("mayor_elected_announced") != 0
                    )
                }
            }
            st.executeQuery(
                "SELECT term, uuid, name, status, applied_at, bio, perks_locked, stepdown FROM candidates"
            ).use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val uuid = uuidOrNull(rs.getString("uuid"), "candidates.uuid") ?: continue
                    val rec = CandidateRecord(
                        uuid = uuid,
                        name = rs.getString("name") ?: "Unknown",
                        status = runCatching { CandidateStatus.valueOf(rs.getString("status")) }
                            .getOrElse { CandidateStatus.ACTIVE },
                        appliedAt = rs.getString("applied_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
                        bio = rs.getString("bio") ?: "",
                        perksLocked = rs.getInt("perks_locked") != 0,
                        stepdown = rs.getInt("stepdown") != 0,
                        perks = mutableSetOf()
                    )
                    candidatesByTerm.computeIfAbsent(term) { ConcurrentHashMap() }[uuid] = rec
                }
            }
            st.executeQuery("SELECT term, uuid, perk_id FROM candidate_perks").use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val uuid = uuidOrNull(rs.getString("uuid"), "candidate_perks.uuid") ?: continue
                    val perk = rs.getString("perk_id") ?: continue
                    candidatesByTerm[term]?.get(uuid)?.perks?.add(perk)
                }
            }
            st.executeQuery("SELECT term, voter_uuid, candidate_uuid FROM votes").use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val voter = uuidOrNull(rs.getString("voter_uuid"), "votes.voter_uuid") ?: continue
                    val candidate = uuidOrNull(rs.getString("candidate_uuid"), "votes.candidate_uuid") ?: continue
                    votesByTerm.computeIfAbsent(term) { ConcurrentHashMap() }[voter] = candidate
                    val counts = voteCountsByTerm.computeIfAbsent(term) { ConcurrentHashMap() }
                    counts[candidate] = (counts[candidate] ?: 0) + 1
                }
            }
            st.executeQuery("SELECT term, candidate_uuid, amount FROM fake_votes").use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val candidate = uuidOrNull(rs.getString("candidate_uuid"), "fake_votes.candidate_uuid") ?: continue
                    val amount = rs.getInt("amount")
                    if (amount != 0) {
                        fakeVotesByTerm.computeIfAbsent(term) { ConcurrentHashMap() }[candidate] = amount
                    }
                }
            }
            st.executeQuery(
                "SELECT term, id, candidate_uuid, title, description, status, created_at, on_start, on_end FROM requests"
            ).use { rs ->
                while (rs.next()) {
                    val term = rs.getInt("term")
                    val id = rs.getInt("id")
                    val candidate = uuidOrNull(rs.getString("candidate_uuid"), "requests.candidate_uuid") ?: continue
                    val record = RequestRecord(
                        id = id,
                        candidate = candidate,
                        title = rs.getString("title") ?: "Untitled",
                        description = rs.getString("description") ?: "",
                        status = runCatching { RequestStatus.valueOf(rs.getString("status")) }
                            .getOrElse { RequestStatus.PENDING },
                        createdAt = runCatching { OffsetDateTime.parse(rs.getString("created_at")) }
                            .getOrElse { OffsetDateTime.now() },
                        onStart = parseList(rs.getString("on_start")),
                        onEnd = parseList(rs.getString("on_end"))
                    )
                    requestsByTerm.computeIfAbsent(term) { ConcurrentHashMap() }[id] = record
                    requestNextId.computeIfAbsent(term) { AtomicInteger(1) }.updateAndGet { maxOf(it, id + 1) }
                }
            }
            st.executeQuery("SELECT uuid, name, permanent, until, created_at FROM apply_bans").use { rs ->
                while (rs.next()) {
                    val uuid = uuidOrNull(rs.getString("uuid"), "apply_bans.uuid") ?: continue
                    val permanent = rs.getInt("permanent") != 0
                    val untilStr = rs.getString("until")
                    val until = if (permanent) null else offsetDateTimeOrNull(untilStr)
                    if (!permanent && until == null) {
                        plugin.logger.warning(
                            "[MayorStore] Skipping invalid temporary apply ban for $uuid with missing or malformed expiry."
                        )
                        continue
                    }
                    val ban = ApplyBan(
                        uuid = uuid,
                        lastKnownName = rs.getString("name") ?: "Unknown",
                        permanent = permanent,
                        until = until,
                        createdAt = runCatching { OffsetDateTime.parse(rs.getString("created_at")) }
                            .getOrElse { OffsetDateTime.now() }
                    )
                    applyBans[uuid] = ban
                }
            }
        }
    }

    private fun upsertFlags(termIndex: Int, current: TermFlags) {
        val flags = current.copy()
        enqueueWrite { c ->
            c.prepareStatement(flagsUpsert).use {
                it.setInt(1, termIndex)
                it.setInt(2, if (flags.electionOpenAnnounced) 1 else 0)
                it.setInt(3, if (flags.mayorElectedAnnounced) 1 else 0)
                it.executeUpdate()
            }
        }
    }

    private fun upsertCandidate(termIndex: Int, rec: CandidateRecord) {
        val snapshot = rec.copy()
        enqueueWrite { c -> upsertCandidateDb(c, termIndex, snapshot) }
    }

    private fun uuidOrNull(raw: String?, source: String): UUID? {
        val uuid = raw?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (uuid == null) {
            plugin.logger.warning("[MayorStore] Skipping $source row with malformed UUID '$raw'.")
        }
        return uuid
    }

    private fun offsetDateTimeOrNull(raw: String?): OffsetDateTime? =
        raw?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }

    private fun upsertCandidateDb(c: Connection, termIndex: Int, rec: CandidateRecord) {
        c.prepareStatement(candidateUpsert).use {
            it.setInt(1, termIndex)
            it.setString(2, rec.uuid.toString())
            it.setString(3, rec.name)
            it.setString(4, rec.status.name)
            it.setString(5, rec.appliedAt?.toString())
            it.setString(6, rec.bio)
            it.setInt(7, if (rec.perksLocked) 1 else 0)
            it.setInt(8, if (rec.stepdown) 1 else 0)
            it.executeUpdate()
        }
    }

    private fun bindRequest(ps: PreparedStatement, termIndex: Int, record: RequestRecord) {
        ps.setInt(1, termIndex)
        ps.setInt(2, record.id)
        ps.setString(3, record.candidate.toString())
        ps.setString(4, record.title)
        ps.setString(5, record.description)
        ps.setString(6, record.status.name)
        ps.setString(7, record.createdAt.toString())
        ps.setString(8, gson.toJson(record.onStart))
        ps.setString(9, gson.toJson(record.onEnd))
    }

    private fun runInTransaction(c: Connection, onCommit: () -> Unit = {}, block: () -> Unit) {
        val prev = c.autoCommit
        c.autoCommit = false
        try {
            block()
        } catch (failure: Throwable) {
            try {
                c.rollback()
            } catch (rollback: Throwable) {
                failure.addSuppressed(rollback)
                fenceConnection(c)
                throw RegistrationUncertain(failure)
            }
            restoreAutoCommit(c, prev)
            throw failure
        }
        try {
            c.commit()
        } catch (failure: Throwable) {
            fenceConnection(c)
            throw RegistrationUncertain(failure)
        }
        onCommit()
        restoreAutoCommit(c, prev)
    }

    private fun restoreAutoCommit(connection: Connection, previous: Boolean) {
        try {
            connection.autoCommit = previous
        } catch (_: java.sql.SQLException) {
            fenceConnection(connection)
        }
    }

    private fun fenceConnection(connection: Connection) {
        healthy = false
        runCatching { connection.close() }
        plugin.logger.severe("[MayorStore] $backendName transaction interrupted. Check storage and reload before continuing.")
    }

    private fun removeVotesForCandidate(termIndex: Int, candidate: UUID) {
        val votes = votesByTerm[termIndex] ?: return
        val counts = voteCountsByTerm.computeIfAbsent(termIndex) { ConcurrentHashMap() }
        val toRemove = votes.filterValues { it == candidate }.keys
        for (voter in toRemove) {
            votes.remove(voter)
        }
        counts.remove(candidate)
    }

    private fun combinedVoteCounts(termIndex: Int): Map<UUID, Int> {
        val real = voteCountsByTerm[termIndex]
        val fake = fakeVotesByTerm[termIndex]
        if (real == null && fake == null) return emptyMap()

        val out = HashMap<UUID, Int>()
        real?.forEach { (candidate, amount) ->
            if (amount > 0) out[candidate] = amount
        }
        fake?.forEach { (candidate, amount) ->
            val total = (out[candidate] ?: 0) + amount
            if (total <= 0) {
                out.remove(candidate)
            } else {
                out[candidate] = total
            }
        }
        return out
    }

    private fun parseList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { gson.fromJson<List<String>>(raw, listType) }.getOrElse { emptyList() }
    }

    private data class TermFlags(
        var electionOpenAnnounced: Boolean = false,
        var mayorElectedAnnounced: Boolean = false
    )

    private data class CandidateRecord(
        val uuid: UUID,
        var name: String,
        var status: CandidateStatus,
        var appliedAt: Instant?,
        var bio: String,
        var perksLocked: Boolean,
        var stepdown: Boolean,
        val perks: MutableSet<String>
    )

    private data class RequestRecord(
        val id: Int,
        val candidate: UUID,
        var title: String,
        var description: String,
        var status: RequestStatus,
        var createdAt: OffsetDateTime,
        var onStart: List<String>,
        var onEnd: List<String>
    ) {
        fun toPublic(): CustomPerkRequest = CustomPerkRequest(
            id = id,
            candidate = candidate,
            title = title,
            description = description,
            status = status,
            createdAt = createdAt,
            onStart = onStart.toList(),
            onEnd = onEnd.toList()
        )
    }
}
