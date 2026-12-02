# TV Hub Receiver for Roku

A small Roku channel that plays what the TV Hub phone app casts to it: live channels, Plex movies and
episodes, and videos. (YouTube and music open in Roku's own YouTube channel.)

## Install (developer mode, free, for your own Rokus)

1. On the Roku remote press: **Home ×3, Up ×2, Right, Left, Right, Left, Right**. Turn on developer mode,
   set a password, and note the address it shows (for example `http://192.168.1.50`).
2. Download `tvhub-roku.zip` from https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub-roku.zip
3. Open the Roku's address in a browser on the same Wi-Fi, sign in (user `rokudev` + your password),
   upload the zip and press **Install**.

Then in TV Hub on your phone: play something, press **📺 Cast** (or the 📺 button), and pick the Roku.

## Notes

- Live channels: Rokus play HLS streams. TV Hub sends Xtream Codes channels as HLS automatically.
- Publishing to the Roku Channel Store needs a Roku developer account and Roku's review.
