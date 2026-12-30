# Discord bot

The game server can act as a Discord bot. It can do two things, and each is off until its channel is set.

**Player count.** A voice channel's name shows how many players are online:

- `🟢 Players online: 23` while the server runs. The count is checked every minute, and the channel is renamed only if it changed and the last rename was at least 10 minutes ago.
- `🔴 Server offline` when the server shuts down normally. After a crash the last number stays until the server is back.

**Purchase posts.** A text channel gets a post for each purchase:

- `👑 A player bought **Plushie Bed** in the Crown Store for 200 Crowns.`
- `🛒 A player bought **500 Crowns** on the website. Thank you!` Subscriptions say `renewed` from the second payment on. The website never tells the game a price, so there is none here.

Hexes bought on the Home screen, refunds and gifts from staff are not posted.

## Setup

1. Open <https://discord.com/developers/applications> and make an application. Choose **Bot** in the menu on the left, then **Reset Token**, and copy the token. It is a password: put it only in the settings file. (The Application ID and Public Key under **General Information** are not the token.)
2. Copy the **Application ID** from **General Information** and open `https://discord.com/oauth2/authorize?client_id=YOUR_APPLICATION_ID&scope=bot&permissions=0` with it to add the bot to the server. The bot always looks offline in the member list.
3. For the player count, make a voice channel at the top of the server. In its permissions, turn off **Connect** for @everyone so nobody joins it. Add the bot itself with **View Channel**, **Connect** and **Manage Channel** turned on.
   For purchase posts, make a text channel and add the bot with **View Channel** and **Send Messages** turned on.
4. In Discord's settings, under **Advanced**, turn on **Developer Mode**. Right click each channel and choose **Copy Channel ID**.
5. Stop the game server, add these lines to `eternia-server.properties` (a file made by an older version does not have them), and start it:

```properties
ETERNIA_DISCORD_BOT_TOKEN=THE_BOT_TOKEN
ETERNIA_DISCORD_PLAYERS_CHANNEL=THE_CHANNEL_ID
ETERNIA_DISCORD_PLAYERS_MINUTES=10
ETERNIA_DISCORD_PURCHASES_CHANNEL=THE_TEXT_CHANNEL_ID
ETERNIA_DISCORD_PURCHASES_NAMES=off
```

With `ETERNIA_DISCORD_PURCHASES_NAMES=on` the posts name the buyer.

The name changes about a minute after the server starts. If it does not, look for `Discord` in the server log: it says what is wrong, and never prints the token.

Only one server may use a channel. Leave these settings out of test servers. Take them out again before going back to a version older than 1.3.0, which refuses to start with settings it does not know.

## How it works

`DiscordBot` owns one background thread that makes every call to Discord, so nothing in the game waits for it. The count is a number already in memory. Shutdown waits four seconds at most.

Discord allows about two renames of one channel in ten minutes (its documentation gives no number, and the bot obeys the wait Discord sends back). With 10 minutes between renames, one is always free for `Server offline`. `ETERNIA_DISCORD_PLAYERS_MINUTES` can go down to 5, but then the offline name is often refused.

After a wrong token, channel or permission the bot stops asking until the next restart, because Discord blocks servers that keep sending refused requests. Channels that are not voice channels are never renamed.

`EterniaServices.onStoreSale` hears of a purchase only after it is saved, and never of a retry. Posts wait in memory, at most 200, while Discord is away. A crash loses those posts, never the purchases. Names are sent as plain text and can never ping anyone.

A new feature belongs in its own class beside `PlayerCountChannel` and `PurchasePosts`, called on the bot's thread through `DiscordApi`.
