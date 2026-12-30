# Discord bot

The game server can act as a Discord bot. So far it does one thing: rename a voice channel to show how many players are online.

- `🟢 Players online: 23` while the server runs. The count is checked every minute, and the channel is renamed only if it changed and the last rename was at least 10 minutes ago.
- `🔴 Server offline` when the server shuts down normally. After a crash the last number stays until the server is back.

## Setup

1. Open <https://discord.com/developers/applications>, choose **New Application**, then **Bot**. Choose **Reset Token** and copy the token. It is a password: put it only in the settings file.
2. Under **OAuth2**, tick the `bot` scope with no permissions, open the link it makes, and add the bot to the server.
3. Make a voice channel at the top of the server. In its permissions, turn off **Connect** for @everyone so nobody joins it. Add the bot itself with **View Channel**, **Connect** and **Manage Channel** turned on.
4. In Discord's settings, under **Advanced**, turn on **Developer Mode**. Right click the voice channel and choose **Copy Channel ID**.
5. Stop the game server, add these lines to `eternia-server.properties` (a file made by an older version does not have them), and start it:

```properties
ETERNIA_DISCORD_BOT_TOKEN=THE_BOT_TOKEN
ETERNIA_DISCORD_PLAYERS_CHANNEL=THE_CHANNEL_ID
ETERNIA_DISCORD_PLAYERS_MINUTES=10
```

The name changes about a minute after the server starts. If it does not, look for `Discord` in the server log: it says what is wrong, and never prints the token.

Only one server may use a channel. Leave these settings out of test servers. Take them out again before going back to a version older than 1.3.0, which refuses to start with settings it does not know.

## How it works

`DiscordBot` owns one background thread that makes every call to Discord, so nothing in the game waits for it. The count is a number already in memory. Shutdown waits four seconds at most.

Discord allows about two renames of one channel in ten minutes (its documentation gives no number, and the bot obeys the wait Discord sends back). With 10 minutes between renames, one is always free for `Server offline`. `ETERNIA_DISCORD_PLAYERS_MINUTES` can go down to 5, but then the offline name is often refused.

After a wrong token, channel or permission the bot stops asking until the next restart, because Discord blocks servers that keep sending refused requests. Channels that are not voice channels are never renamed.

A new feature, such as posting purchases, belongs in its own class beside `PlayerCountChannel`, called on the bot's thread through `DiscordApi`.
