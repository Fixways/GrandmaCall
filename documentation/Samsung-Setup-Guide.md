# Samsung setup guide (Galaxy S24 Ultra)

Open **Nenek > Setup and permissions** and work from top to bottom. Each row shows its real state, and most have a button that opens the right screen. Menu names can differ slightly between One UI versions.

## Must be green

| Row | What to choose | If you skip it |
|---|---|---|
| Local network access | Allow "Nearby devices" or "Local network" | No call can arrive |
| Notifications | Allow | No fullscreen alarm on a locked phone |
| Fullscreen alerts | Allow | Sound and a banner only |
| Alarms and reminders | Normally granted by itself | Android 17 mutes the alarm sound |
| Battery optimisation | **Unrestricted** | The phone stops listening while it sleeps |
| Background activity | Not "Restricted" | Same |

## Strongly recommended

**Never auto sleeping apps**

1. **Settings > Battery > Background usage limits > Never auto sleeping apps**.
2. Press **+** and add **Nenek**.
3. Back in Nenek, press **I have added it**. Android does not let the app check this itself.

**Appear on top**

This opens the fullscreen alarm while you are in YouTube or a game. Without it you get sound, vibration and a banner.

1. Press **Open settings** in that row and switch Nenek on.
2. If the switch is grey or you see "Restricted setting": open **App info** for Nenek, press the **three dots** at the top right, choose **Allow restricted settings**, and try again. Android does this to every app that did not come from a store.

**Maximum alarm volume**

- Press **Allow maximum volume**. Until you do, a call uses your current alarm volume.
- Run **Test alarm** once with the phone away from your ears.

**Do Not Disturb**

- Press **Give access**, so the app can warn you when alarms are blocked.
- In **Settings > Notifications > Do Not Disturb**, make sure alarms are allowed as an exception.

**Pause app if unused**

- Switch it off for **both** apps. You rarely open them, so Android may otherwise remove their permissions after a few months.

## Restart after an update

If the phone restarts during the night, Nenek starts listening again before you unlock it. Check this once: restart the phone, do **not** unlock it, and call from Grandma's phone.

## What Android does not allow

- **Force stop.** After **Force stop** in App info, Nenek stays off until you open it again. No app can prevent this.
- **Total silence.** If Do Not Disturb blocks alarms, no app can override it. Nenek still vibrates and lights up where Android permits.
- **Headphones.** Nenek asks for the phone speaker and never raises the volume while headphones are connected, so your normal alarm volume applies. Keep that fairly high.
- **Phone calls.** During a call the alarm sound is quiet, because the phone is at your ear. Vibration and the screen still work.
- **No Wi-Fi.** If you leave the house or the router is off, calls cannot arrive. Grandma then sees TAK BERJAYA after 30 seconds. The notification on your phone says that Wi-Fi is disconnected.

## Reading the Nenek dashboard

| Headline | Meaning |
|---|---|
| LISTENING (green) | Ready |
| FIX THIS FIRST (yellow) | Listening, but the setting it names could make you miss the alarm |
| NOT PAIRED (yellow) | Pair Grandma's phone |
| NOT READY (red) | Wi-Fi, permission or service problem, named below the headline |

**Paired device** turns green only after Grandma's phone has really connected since Nenek last started listening. Yellow, "Not verified since start", is normal after a restart. Press **Test connection** on Grandma's phone to check.
