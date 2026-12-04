# Xbox 360 Experience

An optional dashboard that takes the library's place and recreates the Xbox 360 dashboard as it
looked after the fall 2012 update (the last "Metro" dashboard). It is off by default. To turn it
on, tap **Xbox 360** on the side bar, just above Settings (along the bottom bar in portrait;
with a controller, it is in the Start menu). The dashboard opens at once. While it is on there is
no side bar (the 2012 dashboard had none): the **standard interface** tile on the dashboard's
settings channel turns it off, as does the Start menu with a controller (with Undo). The choice is kept between
sessions (`ui_look` preferences, key `x360_experience`). With it off, the app is as before, apart
from the switch on the side bar.

While it is on, **every screen of the app takes the 2012 look**, not only the dashboard: Settings,
the game sheet, profiles, content, controls, drivers, dialogs and the in-game menu (see
[Every screen](#every-screen)).

## What it recreates

- **Channels across the top**, lowercase, with the current one in white and the others in
  grey: `search · home · social · games · apps · settings`. Search sits left of home, where Bing was;
  games comes right after home and social, as in the 2012 order. TV, movies and music have no
  counterpart here and are left out.
- **The 2012 grid**: three tiles high and five wide (2011 had two by four), with a large tile on
  the left of the main channels and square, wide and tall tiles beside it. Laid out on a 1280×720
  reference canvas and scaled, so a 16:9 picture keeps the console's proportions; wider phones get
  a centred picture, portrait lays the same grid on its side.
- **Tiles**: flat green with a white glyph and a lowercase label, or a game's art with its title.
  The selected tile grows to 1.08× (less on a tile so big that would climb over its neighbours, like the player on the social page), lifts on a shadow, gets a white frame, a quick flash and a
  sheen in its corner.
- **A dark theme**: a charcoal gradient falling to near black, a faint light from the upper left,
  the player's name, line and picture in the top right corner of every channel. The picture is the one
  set in the profile's own screen (a green tile with a person until there is one); it is the same in the
  Guide and beside the name on the social page, and the name and picture are read again each time the
  dashboard comes back in front, so a renamed profile or a new picture shows at once.
- **Motion**: channels slide with a long settle and their columns trail slightly (parallax); the
  tiles fly in column by column when the dashboard appears; drilling into "my games & apps" zooms
  through, coming back settles the dashboard behind it.
- **Home** fills the grid with nine tiles, as the 2012 home did: the game you were playing in the
  big window at the top left, where the disc tile was; **my pins** and **recent** under it (the
  update renamed Quickplay to Recent and put My Pins just below that window); and beside it, where
  the console ran its five promotions and its Kinect tile, one of your games in a big spotlight (a
  different one each day), "my games & apps", three more of your games and updates & DLC. A short
  library leaves the app's own tiles (game folders, controller test, content) in the game slots.
- **Every channel full**: the 2012 update fitted nine to twelve tiles on each channel, so games,
  apps and settings use all five columns too (games is the exception, laid out as that page was; see its row below). Social is laid out as the console's social page was:
  three green tiles stacked down the left, the player standing on the rest of the page.
- **Startup**: when the experience opens (each app start, and when it is turned on), streaks of
  green light cross a dark screen, meet in a line and the app's mark rises out of the glow before
  the tiles fly in. Any button or a tap skips it.
- **Sign-in notice**: right after the startup (once per app start, and when the experience is turned
  on) a closed ring holding the app's mark slides up from the bottom edge while a green sweep goes round
  it, then a charcoal pill opens out from it and the player's name reads "signed in". After a few
  seconds the name goes, the pill closes round the ring again and the ring slides down. It has the
  sign-in sound. Drawn in code in the console notice's greys (a flat pill with a faint pale glow, a dark
  ring in four grey quarters with the sweep settling on the player's own, and a silver ball), placed
  at the bottom centre as the console's was, with none of its art.
- **Sounds** (on by default; Settings → Interface → Xbox 360 Experience sounds, or the sounds tile on the settings channel), one
  for each kind of moment, each with a short room reverb, following the media volume:

  | Moment | Sound |
  | --- | --- |
  | The selection moves | A recording |
| Moving about the screens a tile opens (settings, profiles, controls, drivers…) and up and down the Guide | A recording, its first beat |
  | Up onto the channel names | The move recording |
  | Nothing further that way | A soft, dull knock |
  | Changing channel | A recording, one going right and one going left |
  | Selecting a green tile (settings, apps, my games…) | A recording |
  | Going back | A recording |
  | A game's sheet, the search keyboard | The select recording |
  | Closing a panel or the keyboard, leaving the experience from the guide | The select recording |
  | Pinning / unpinning | The select / back recordings |
  | Starting a game | A recording |
  | Typing a search | A very short soft key |
  | The sounds switch in the guide | A click and two short notes |
  | New games found | The achievement recording |
  | The sign-in notice | The login recording |
  | Startup | A chord that swells and brightens, with a bell at the flash |

## Adapted to the app

| Channel | Tiles |
| --- | --- |
| search | A dark search bar across the whole width, as Bing's was (name or Title ID); the matching games under it once you type. Its keyboard follows the console's: the text on top, a–z with the numbers beside them, Cursor (LB, with an arrow) / Symbols (LT) / Caps (L3) and Cursor (RB) / Accents (RT) / Done down the sides, each with its button drawn as on the console, Backspace and Space at the foot; X backspace, Y space, LB / RB move the cursor, LT symbols, RT accents, L3 caps, Start done, B closes |
| home | Continue (plays the last game you played), my pins, recent, the game you were playing big in the middle, and five more games or the app's own tiles |
| social | Three tiles down the left: who plays (profiles, sign in/switch/create), phone as controller, controls (which holds the controller test and the key mapping); the player's picture, name and line at the top left of the stage and the mannequin standing on it. Time played is in the player's line; the controller test, touch controls and most played game are on the apps and games channels |
| games | As the 2012 games page was laid out: three green tiles down the left (my games & apps, pins, search games); two columns of bigger tiles beside them, a column and a half wide and a row and a half tall (your most played game, then three more of yours); and three lighter tiles down the right (two more games as lines of a list, with their small cover, and recent). A short library leaves install content, updates & DLC and game folders in the big slots, and controller test and phone as controller in the right ones. A collection is chosen under show me in my games & apps |
| apps | Updates & DLC, install content, GPU drivers, controls, touch controls, diagnostics, compare runs, user data, app updates, about, game folders, phone as controller, controller test |
| settings | System (Settings), preferences (Interface), profile, language, data & backup, game folders, GPU drivers, **standard interface** (turns the experience off), about, sounds on/off, app updates, controls, **turn off** (closes the app, as the console's tile switched it off) |

Pins are the library's favorites; "my games & apps" is the whole library with the filters on the
left (all games, pins, recent, each collection). It sits on the same background as home (or the
picture you chose for it), as does every other page of the experience, and shows about five cards
whole with the next one cut off at each edge, the chosen card in the middle. Games start through the library's own launch flow
(`GameActions.play`: who plays, multi-XEX picks, content still on the disc) and its dialogs; X opens
the existing game sheet. Every other tile opens the app's existing screen, and Back returns to the
dashboard. The setup assistant still runs in the standard library (first run, or from About) and
the dashboard comes back when it closes.

## Your own startup and sounds

Settings → Interface has two options for making the experience your own; neither ships any files.

- **Xbox 360 Experience startup**: choose a video (MP4 or WebM, up to 200 MB) and it plays instead
  of the built-in animation each time the dashboard opens, with its own sound, or with your own
  `startup` sound in its place when you have one (the video then plays silent). Any button (the A button too, even over a video) or a
  tap skips it; a video Android cannot play falls back to the built-in animation. **Use built-in**
  goes back to it. **Startup video loudness** plays it, or your startup sound over it, louder than
  the file (+6 dB by default, up to +12 dB), since video players often raise loudness and a plain
  one sounds quiet beside them.
- **Xbox 360 Experience sound pack**: choose a folder of WAV, OGG or MP3 files (up to 2 MB each,
  short is best) named after the moments they replace. Case, spaces, dashes and underscores in the
  names do not matter, and any moment left out keeps its built-in sound. A file that will not load
  plays the built-in sound instead. Your files play at their own volume. **Edit sounds** opens a
  small box of every sound, the sounds down a white left side and the chosen one on a grey right
  side (its name, where it comes from, and lighter-grey rows to hear it, choose a file of its own
  (WAV, OGG or MP3) or put the built-in one back), without a folder.

| File name | Moment |
| --- | --- |
| `move` | Moving between tiles |
| `move_settings` | Moving about the screens a tile opens (settings, profiles, controls, drivers…), and up and down the Guide |
| `header` | Reaching the channel names |
| `edge` | Nothing further that way |
| `channel_next`, `channel_prev` | Changing channel right / left |
| `select` | Selecting a green tile |
| `back` | Going back to home |
| `open`, `close` | Opening / closing a panel or the keyboard |
| `pin`, `unpin` | Pinning / unpinning |
| `launch` | Starting a game |
| `key` | Typing a search |
| `toggle` | The guide's sounds switch |
| `notify` | New games found |
| `login` | The sign-in notice after the startup |
| `startup` | The startup: over the built-in animation, or in place of your video's own sound. It plays on a player of its own, so it can run longer than the animation (it carries on over the dashboard; skipping the startup fades it) |

The files are copied into the app (`files/x360-custom`), so the originals can be moved or deleted.

## The Guide, your tiles, your background, your backup

These follow [DashX360](https://youtube.com/@zivvoz) by ZivvoZ, a fan-made Xbox 360 dashboard for
Windows; they are written anew for Android, with none of DashX360's code or artwork.

- **The Guide**: Back + Start together (or the Xbox / Home button where the pad sends it, or a tap
  on the player in the top right, or on **Select + Start** in the legend along the foot of the dashboard) opens a panel over the dimmed dashboard: the player at its head,
  and three tabs. **games & apps** lists your last five games (A plays), then my games & apps, my
  pins and home; **profile** has who plays, phone as controller, controller test, controls and
  touch controls; **settings** has system, preferences, sounds on/off, standard interface and turn
  off. Left / right or LB / RB change tab, up / down move, A chooses, B (or the chord again) closes.
  The chord works in either order, and Select or Start pressed alone do nothing on the dashboard:
  it takes them itself, because Android turns a gamepad button nobody handled into a confirm press
  (which launched the game under the cursor when Start came first).
- **Game art**: X, or a long press, on a game opens its menu: play, details, pin and **game art**.
  Game art has the places to look along the top (LB / RB): **SteamGridDB**, **XboxUnity** (the
  cover library Aurora uses) and **your files**. Under them are the
  game's two pictures: its **Box Art**, shown in my games & apps and on the small tiles, and its
  **Hero**, shown on the game's tiles on the dashboard (my games & apps keeps the box art). A on one lists what the chosen place has for
  it, side by side as it will look (a cover that comes as a whole case is cut down to its front),
  and you pick one; with your files you choose a picture of yours. X clears it.
  XboxUnity is looked up by the game's Title ID and has covers only: for the
  Hero they offer those covers, a band across the middle of the front filling the big tile.
  SteamGridDB finds the game by its name and has real wide heroes as well as box art; it needs an API key of your own, free with a
  SteamGridDB account (Preferences → API), typed in under the pictures (shown as dots unless the
  eye is pressed). It is stored encrypted with a key held in the Android Keystore, in its own
  preferences file that Android's backup and device transfer leave out, as does the experience's
  export; it is only ever sent to steamgriddb.com, over HTTPS. The Guide's **find box art for all games** takes the first cover found for each
  game that has none of yours yet; it says so when every game already has one, or has no Title ID to look it up by, instead of "0 of 0 found".
- **Your own tiles**: X, or a long press, on one of the app's tiles opens a sheet to give it a picture and a name of your own. It still opens the
  same thing; **Reset** gives it back the dashboard's look.
- **Background** (Settings → Interface): a picture of yours behind the tiles, darkened by **Background
  dimming** (45% by default) so the tiles stand out; **Use built-in** goes back to the grey.
- **Backup** (Settings → Interface): **Export** saves the startup video, sounds, tile pictures and
  names, background and the experience's settings (not whether it is on) to one .zip; **Import**
  brings a backup back, replacing what is there.

## Every screen

The rest of the app follows the experience through its design system (`XdSkin` in
`ui/design/XdTheme.kt`), so each screen changes without being rewritten:

- **Colours**: the dashboard's dark greys, with the Xbox green for what is chosen or focused and
  white words on it; controller screens no longer take their colour from the game's cover.
- **Words**: Open Sans (standing in for Segoe), titles lighter; page names big, light and
  lowercase at the top left, as the 2012 pages wrote "system settings".
- **Square corners** everywhere (buttons, cards, covers, lists, menus), as Metro drew them.
- **No side bar**: the 2012 dashboard had none. Each screen has a back arrow by its name, which
  goes back to the dashboard where the screen has no other way back.
- **Lists of sections** (Settings, the game sheet…): the chosen line filled with the green. In
  landscape, by touch as with a controller, the lines run down a white left side and what the
  chosen one holds sits on a dark-grey right side.
- **The dashboard's grey backdrop** behind every page, a game's art only a faint wash over it.
- **The in-game menu** (the side bar over a game), after the console's Metro guide: a charcoal band
  across the top with the game's art, its name in light lowercase type, how it is and the figures,
  a green rule under it; the categories as a white list down the left (the chosen one filled
  green); and the rows of the chosen category on a grey right side, under its name in large light
  type, as lighter-grey boxes with square pills and switches, the one the controller is on in a
  white frame. In portrait, the categories are square tabs over the same grey rows.
- **Single-page screens** that have a summary (Game folders, About, Test controllers, Phone
  controller, Diagnostics, Compare runs): in landscape a white left side with a green tile of the
  screen's icon and the summary (what it is, the count, the filters, the games to compare), and the
  page's boxes on a grey right side in the lighter grey. In portrait the summary sits on top.
  Test controllers and the key mapping page are the exception: their white left side holds the
  controller drawing alone (no tile), which does not scroll: the drawing takes exactly the room
  the side has, as large as its height and width allow, so all of it always shows. The grey right
  side holds the readings or the keys. The test draws LT and RT at their real travel (0 to 255):
  a pad that sends the L2/R2 key as well as the axis does not jump to 255, and a pad with only the
  key reads as fully pulled.
- **Dialogs** as a light band across the whole screen, dark words on it, the same wherever they
  open from (the dashboard or a settings panel), and the button legend in lowercase.

The experience is turned off from the dashboard (settings channel → standard interface) or, with a
controller, from the Start menu.

## Controls

| | Controller | Touch |
| --- | --- | --- |
| Move | Stick or d-pad; past a channel's edge into the next | — |
| Channels | LB / RB; up to the channel names, then left/right | Swipe, or tap a name |
| Open | A | Tap (a game: tap to select, tap again to play) |
| Game sheet | X | Long press |
| Pin / unpin | Y | — (from the game sheet's favorite) |
| Back | B: to home, then the app's own "press again to leave" | Back |

The dashboard hides the system bars while it is on screen, as a console has none.

## Not included

No Microsoft logos, artwork, avatars, boot animation or fonts. The sounds are synthesized
in code (`X360Synth`, rendered once into the app's cache), except those that are recordings kept
in `res/raw` as the project owner chose: moving (which the channel names share), moving in settings,
select (which opening, closing and pinning share), back (which unpinning shares), launch, changing
channel left and right, signing in and news (`x360_move`, `x360_move_settings`,
`x360_select`, `x360_back`, `x360_launch`, `x360_page_left`, `x360_page_right`, `x360_login`, `x360_notify`). A recording is
trimmed of silence and levelled when it is loaded, to the loudness of the sound it stands in for, so
any 16-bit WAV dropped in under that name plays on time at the right volume. A sound pack or **Edit sounds** replaces any of them like any
other. The startup sequence is drawn in code
around the app's own mark, the type is Open Sans (SIL OFL, from the
designer of Segoe; `assets/font-licenses/OpenSans-OFL.txt`), the glyphs are the app's own icons, and
the social channel's figure is a plain mannequin holding the player's place.

## Code

`app/src/main/java/xendroid/compose/ui/x360/`: `X360Experience` (the preference), `X360Theme`
(colours, type, the 1280×720 metrics), `X360Grid` (pure controller movement, tested in
`X360GridTest`), `X360Model`, `X360Pages` (the channels' tiles), `X360Tiles`, `X360Dashboard`,
`X360GamesView`, `X360Startup`, `X360Synth` (tested in `X360SynthTest`) and `X360Sounds`.
`AppNavHost` swaps it in for the library and adds `settings/{section}`.
