# Admin Display Reward Commands

```text
/mayor admin reward
/mayor admin reward tracks
/mayor admin reward groups
/mayor admin reward users
/mayor admin reward health
/mayor admin reward sync
/mayor admin reward default <RANK|TAG|BOTH>
/mayor admin reward list
/mayor admin reward list <track|group|user>
/mayor admin reward inspect <track|group|user> <target>
/mayor admin reward add <track|group|user> <target> <RANK|TAG|BOTH>
/mayor admin reward edit <track|group|user> <target> <RANK|TAG|BOTH>
/mayor admin reward remove <track|group|user> <target>
/mayor admin reward rank group <group>
/mayor admin reward tag id <id>
/mayor admin reward tag display <text>
/mayor admin reward tag description <text>
/mayor admin reward tag before_rank <true|false>
```

Fallback command root: `/mayor`.

`tag display`, `tag description` and `tag before_rank` need `mayor.admin.reward.edit`. Every other change also needs `mayor.reward.authority`, because it decides which players receive the reward.
