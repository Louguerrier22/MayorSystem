# MayorSystem Addons

MayorSystem exposes one public API service for addons: `mayorSystem.api.MayorSystemApi`.

Addon jars should compile against `io.github.louguerrier22:mayorsystem-api:<version>`. At runtime, addons load the live API from Bukkit `ServicesManager`.

Install the addon and restart the server. When an addon registers perk sources, MayorSystem adds missing perk settings and keeps existing custom values.

Supported addon operations:
- read immutable snapshots of active MayorSystem state;
- listen to MayorSystem events;
- register addon-provided perk sections;
- unregister cleanly on addon disable.

Do not depend on `MayorPlugin`, platform classes, services, stores, commands, menus, or config internals.

See [How to make an addon](how-to-make-addon.md).
