import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import project from '../src/data/project.json' with { type: 'json' };

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const output = path.join(root, 'src', 'data', 'generated-release.json');
const apiJarUrl = mavenCentralJarUrl(project.apiCoordinate);
const userAgent = 'Louguerrier22/MayorSystem-docs-build';

function mavenCentralJarUrl(coordinate) {
  const [groupId, artifactId, version] = coordinate.split(':');
  if (!groupId || !artifactId || !version) {
    throw new Error(`Invalid Maven coordinate: ${coordinate}`);
  }
  const groupPath = groupId.replaceAll('.', '/');
  return `https://repo1.maven.org/maven2/${groupPath}/${artifactId}/${version}/${artifactId}-${version}.jar`;
}

function assetUrl(release, matcher) {
  return release.assets?.find((asset) =>
    matcher(asset.name) && asset.browser_download_url?.startsWith(`${project.repository}/releases/download/`),
  )?.browser_download_url ?? null;
}

function isPluginJar(name) {
  return /^MayorSystem-.*\.jar$/i.test(name) && !/-(?:api|all|sources|javadoc)\.jar$/i.test(name);
}

function stableVersion(value) {
  const version = typeof value === 'string' ? value.replace(/^v/i, '') : '';
  return /^\d+\.\d+\.\d+$/.test(version) ? version : null;
}

function newestFirst(left, right) {
  return right.version.localeCompare(left.version, 'en', { numeric: true });
}

async function fetchReleaseData(url, headers, channel) {
  try {
    const response = await fetch(url, { headers, signal: AbortSignal.timeout(10_000) });
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`);
    }
    return await response.json();
  } catch (error) {
    console.warn(`[site] ${channel} release data unavailable: ${error.message}`);
    return null;
  }
}

function latestGitHubRelease() {
  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': userAgent,
  };
  if (process.env.GITHUB_TOKEN) {
    headers.Authorization = `Bearer ${process.env.GITHUB_TOKEN}`;
  }

  return fetchReleaseData('https://api.github.com/repos/Louguerrier22/MayorSystem/releases/latest', headers, 'GitHub');
}

function modrinthReleasePage(id) {
  return `${project.modrinth}/version/${id}`;
}

function modrinthPluginRelease(release) {
  const version = stableVersion(release.version_number);
  if (!version || release.status !== 'listed' || release.version_type !== 'release' ||
      !release.loaders?.includes('paper') || !/^[a-z0-9]{8}$/i.test(release.id)) {
    return null;
  }

  const jars = release.files?.filter((file) =>
    isPluginJar(file.filename) && file.url?.startsWith('https://cdn.modrinth.com/'),
  );
  const jar = jars?.find((file) => file.primary) ?? jars?.[0];
  if (!jar) {
    return null;
  }

  return {
    version,
    publishedAt: release.date_published || null,
    releaseUrl: modrinthReleasePage(release.id),
    pluginJarUrl: jar.url,
    source: 'modrinth-release',
  };
}

async function main() {
  const fallback = {
    version: project.version,
    publishedAt: null,
    releaseUrl: modrinthReleasePage(project.modrinthReleaseId),
    pluginJarUrl: project.modrinthPluginJar,
    source: 'fallback',
  };
  const [github, modrinth] = await Promise.all([
    latestGitHubRelease(),
    fetchReleaseData('https://api.modrinth.com/v2/project/mayorsystem/version?loaders=%5B%22paper%22%5D&include_changelog=false', {
      'User-Agent': userAgent,
    }, 'Modrinth'),
  ]);

  const candidates = [];
  const version = stableVersion(github?.tag_name);
  const publicGitHub = version && !github.draft && !github.prerelease ? github : null;
  const gitHubJar = publicGitHub && assetUrl(publicGitHub, isPluginJar);
  if (gitHubJar) {
    candidates.push({
      version,
      publishedAt: publicGitHub.published_at || null,
      releaseUrl: `${project.repository}/releases/tag/${publicGitHub.tag_name}`,
      pluginJarUrl: gitHubJar,
      source: 'github-release',
    });
  }
  if (Array.isArray(modrinth)) {
    candidates.push(...modrinth.map(modrinthPluginRelease).filter(Boolean));
  }
  const release = [...candidates, fallback].sort(newestFirst)[0];
  const data = {
    ...release,
    name: `MayorSystem ${release.version}`,
    apiJarUrl: (publicGitHub && assetUrl(publicGitHub, (name) => /^MayorSystem-.*-api\.jar$/i.test(name))) || apiJarUrl,
  };

  await mkdir(path.dirname(output), { recursive: true });
  await writeFile(output, `${JSON.stringify(data, null, 2)}\n`);
}

await main();
