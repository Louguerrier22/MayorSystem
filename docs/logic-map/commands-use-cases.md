# Commands And Use-Cases

```mermaid
flowchart LR
    Player["Player or Console"]
    Cloud["CloudBootstrap + MayorCommands"]
    FeatureCommands["Feature command modules\nCandidates, Elections, Perks, System, Maintenance"]
    Settings["CommandContext\nSettings shortcuts, parsing and feedback"]
    Menus["Menus and chat prompts"]
    PlayerCases["PlayerElectionCommandUseCases\nApplyCandidate, Vote, StepDown"]
    AdminCases["AdminUseCases\nsettings, elections, candidates, perks, display rewards"]
    Facade["AdminActions\ncompatibility delegate"]
    Services["Existing services\nTermService, PerkService, ApplyFlowService"]
    Repo["ElectionRepository"]
    Result["ActionResult / messages / GUI refresh"]

    Player --> Cloud
    Cloud --> FeatureCommands
    FeatureCommands --> Settings --> AdminCases
    FeatureCommands --> PlayerCases
    FeatureCommands --> AdminCases
    Menus --> PlayerCases
    Menus --> AdminCases
    Facade --> AdminCases
    PlayerCases --> Services
    AdminCases --> Services
    AdminCases --> Repo
    PlayerCases --> Repo
    Services --> Result
    AdminCases --> Result
    PlayerCases --> Result
```

Commands and GUIs should parse input, enforce permissions, call a use-case or service, then render the result.

Feature modules declare the command names, permissions, configuration keys and messages. Shared settings handlers pass changes to the settings use case, which checks authorization and applies the update. Menu shortcuts keep their own access checks.
