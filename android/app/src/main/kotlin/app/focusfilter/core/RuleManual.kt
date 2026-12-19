package app.focusfilter.core

/**
 * The manual shown in the app for the written rules. Every example line is checked by the tests, so the manual can't
 * drift away from what the parser accepts.
 */
object RuleManual {
    /** Lines used in the text below. Each must parse. */
    val examples = listOf(
        "block instagram/reels when weekdays",
        "open instagram messages",
        "lock 22:00-07:00",
        "lock 22:00-07:00 pause",
        "lock when downtime",
        "lock until 2026-12-20",
        "block everything when downtime strict",
        "block app:com.reddit.frontpage",
        "open instagram messages when weekdays",
        "limit instagram/reels 30m",
        "block instagram when usage instagram/reels over 20m",
        "hide public-stories",
        "block everything when downtime",
        "allow com.google.android.apps.maps when downtime",
        "allow com.google.android.deskclock when downtime",
        "downtime 23:00-07:00 daily",
        "unblock instagram when sat 15:00-17:00",
        "define work = 09:00-17:00 weekdays",
        "block snapchat when work",
        "check gambling, \"adult content\"",
        "uncheck gambling on com.example.casino",
        "block com.reddit.frontpage when 22:00-06:00 delay 6h",
        "limit snapchat 1h when weekdays",
        "limit \"games\" 5h per week",
        "block \"games\" when usage \"games\" over 6h per week",
        "block \"games\" when sat 15:00-16:00",
        "block \"games\" when usage \"games\" over 1h",
        "limit \"games\" 90m",
        "allow com.example.studygame when app \"games\"",
        "# block instagram/reels",
        "intent instagram",
        "intent instagram/reels",
        "intent \"games\" when weekdays",
        "protect com.google.android.apps.maps",
        "block \"games\" trial until 2026-12-21T17:46",
        "block \"games\" trial 7d",
        "block \"social media\" when wifi \"Library\"",
        "block \"games\" when near 51.5007,-0.1246 200m",
        "session study 45m only com.android.calculator2 strict",
        "session deep 50m block \"social media\" \"games\"",
        "session morning 90m start 09:00 weekdays block com.instagram.android",
        "session deep 50m strict break 5m block com.instagram.android",
        "session deep 50m strict break 5m every 25m block com.instagram.android",
        "session study strict block com.instagram.android when calendar \"Study\"",
        "mute com.instagram.android when driving",
        "require extension firefox-nightly",
        "require browser firefox-nightly",
        "require browser edge except com.example.bank",
        "block com.snapchat.android when charging",
        "block \"social media\" when focus",
        "pause instagram 10s",
        "pause \"social media\" 15s for 10m when weekdays",
        "allow \"Subway Surfers\" when weekends priority 10",
        "block instagram when strikes instagram over 5",
        "block \"social media\" when strikes \"social media\" over 15 per week",
    )

    val text: String = """
WRITTEN RULES

One rule per line. Rules add to your switches: they can turn a section on, set a tighter limit, block an app, or (with allow) let an app through a downtime. They never switch one of your own switches off.

SHAPE
  ACTION  WHAT  [when CONDITION]  [delay 2h]   # comment

ACTIONS
  block WHAT          blocks the app or section
  allow WHAT          lets it through a downtime, other rules' blocks, and App review (AI) blocks, while its `when` is true
  unblock WHAT        cancels a block of the same or a wider scope
  unallow WHAT        cancels an allow
  limit TARGET 30m    a daily allowance for an app or section
  limit TARGET 30m when weekdays     blocks it only when that is true AND the time is used
  hide SECTION        blocks a section (same as blocking it)
  unhide SECTION      cancels a hide
  check CATEGORY, …   the AI review tags your apps; blocks the ones in these categories
  uncheck CATEGORY, …   cancels a check
  downtime CONDITION  says when downtime is (what `when downtime` means, and when the screen options apply). On its own it blocks nothing
  block everything when downtime     pauses every app except the Allowed during scheduled downtime list (add strict to pause those too)
  lock 22:00-07:00    nothing that loosens can be started. Also lock when CONDITION and lock until DATE; pause (clock windows only) freezes waiting timers
  define NAME = COND  gives a condition a name to use after when
  intent WHAT         opening the app asks "what are you here for?" and for how long (5, 10, 15 or 30 min); when the time is up it asks again. Adding it is instant, removing it waits.
  keepalive APP       with device owner and its lock on, Android refuses to force stop the app, and it is never suspended. Blocking it still covers it. It can't stop Android closing it when memory runs out.
  protect APP         the uninstall screens for this app are locked (the system dialog, its App info page and its Play Store page). Removing the line waits for the Protection delay.

WHAT
  "games"            a quoted word is a CATEGORY: every app the AI check tags with it ("games", "social media", "shopping"). Needs your API key.
  instagram, snapchat, or a package name such as com.reddit.frontpage
  instagram/reels  instagram/explore  instagram/stories  instagram/home
  snapchat/stories  snapchat/public  snapchat/spotlight
  app:PACKAGE is the same as the package name (the Mac writes apps that way)
  everything (or otherwise) means every app
  hide / unhide use: reels explore instagram-stories instagram-home snapchat-stories public-stories spotlight

WHEN
  09:00-17:00        a time window (22:00-06:00 runs through midnight)
  weekdays  weekends  daily  mon,tue,sat
  downtime           a downtime is running (a schedule or a downtime line)
  usage TARGET over 20m   time used today on an app, section or category is over that (usage "games" counts all games together)
  app TARGET         the rule's app or section is this one (app "games" = a game app)
  not, and, or, ( )  combine them; two conditions side by side mean and
  a name from define

WHICH RULE WINS
  The most specific target wins: a section beats its app, an app beats a category, a category beats "everything".
  unblock / unallow cancel a block / allow of the same or a wider scope.
  At the same scope, block beats allow.
  check / hide rules stack; uncheck / unhide cancel them.

TIGHTENING IS INSTANT, LOOSENING WAITS
  Instant: adding block, limit, hide, check, downtime, a new define, or a comment; removing allow, unblock, uncheck or unhide.
  Waits for the delay: adding allow, unblock, uncheck, unhide; removing a block, limit, hide, check, downtime or define.
  The wait is the delay of whatever the line touches (Instagram, Snapchat, limits, app review), at least the Written rules delay. An allow also waits at least the scheduled-downtime delay.
  A line's own delay (… delay 6h) is how long removing it waits; on an allow it can only make the wait longer.
  The loosening lock, if on, refuses loosening changes inside its window. That includes ending or removing downtime, allowing apps during it, and approving apps in App review (AI); only the screen options (brightness, dimming, black and white) are outside it.

PAUSING A LINE
  Put # at the start of a line to switch it off without deleting it, and take the # away to bring it back.
  A # line does nothing. Commenting out a block, limit or other restriction counts as removing it, so it waits for the delay; commenting out an allow is instant.

EXAMPLES
  Games only on Saturday 3 to 4 pm is the reverse: block them always, then unblock that hour:
      block "games"
      unblock "games" when sat 15:00-16:00
  No games on Saturday 3 to 4 pm:        block "games" when sat 15:00-16:00
  Games lock after an hour of play:      block "games" when usage "games" over 1h
  An hour and a half of games a day:     limit "games" 90m
  One study game is always fine:         allow com.example.studygame when app "games"
  Ask before Instagram opens:             intent instagram
  Ask before games, on weekdays:          intent "games" when weekdays
  Ask before one section opens:           intent instagram/reels      (also instagram/explore, instagram/stories, instagram/home, snapchat/stories, snapchat/spotlight; asks each time you reach that section and again when the time is up)
  Keep Maps from being uninstalled:       protect com.google.android.apps.maps
  Keep a model server running:            block com.termux   and   keepalive com.termux
  Lock Instagram after 5 tries today:     block instagram when strikes instagram over 5      (a strike is one time the block screen came up for it)
  Lock social apps after 15 tries a week: block "social media" when strikes "social media" over 15 per week
  Make a rule win a clash:                allow "Subway Surfers" when weekends priority 10    (higher number wins; 0 is the default; otherwise the more specific rule wins, and block beats allow on a tie)
  Only on a Wi-Fi network:                block "social media" when wifi "Library"
  Only near a place:                      block "games" when near 51.5007,-0.1246 200m      (latitude,longitude, then 50m to 50km; needs location access)
  A focus session you start by hand:      session deep 50m block "social media" "games"      (add strict so it can't be ended early). Or block everything except some apps:  session study 45m only com.android.calculator2 strict
  A session that starts by itself:        session morning 90m start 09:00 weekdays block com.instagram.android      (days: weekdays, weekends, daily or mon,wed,fri)
  One break a day in a strict session:    session deep 50m strict break 5m block com.instagram.android      (up to 15m; the strict lock stays on during it)
  Breaks that come by themselves:         session deep 50m strict break 5m every 25m block com.instagram.android      (a 5-minute break after every 25 minutes; breaks up to 60m, every 5m at most often; strict is optional here)
  A session while a calendar event runs:  session study strict block com.instagram.android when calendar "Study"      (starts when an event with Study in its title starts, ends when it ends; a length caps it, e.g. session study 2h …; deleting the event ends it only after your delay)
  Browser only with the extension:        require extension firefox-nightly      (also firefox, firefox-beta or a package name; the extension must be running and allowed in private windows, or the browser shows a block screen; needs the extension's heartbeat, see Status)
  Only one browser at all:                require browser firefox-nightly      (that browser needs the extension, as above; every other browser, and any web page shown inside another app such as a web view or custom tab, is blocked. Also edge or a package name; only Firefox and Edge can be checked, so any other browser named here stays blocked, and Chrome on Android can't run the extension at all. Apps that must show web pages, for example a bank, go after except: require browser edge except com.example.bank. Sign-in and payment pages from Google Play services and Settings are never blocked)
  Silence an app's notifications:         mute com.instagram.android when driving      (needs notification access; removing a mute line waits like any loosening)
  More conditions:                        block com.snapchat.android when charging      (also: when driving, when calendar, when calendar "exam", when bluetooth "My car")
  Lines that apply during a session:      block "social media" when focus      (or when focus deep for one session)
  Open Instagram on Messages, not Home:   open instagram messages      (or  open instagram messages when weekdays ; removing it waits for the Instagram delay)
  Stop loosening during downtime:         lock when downtime      (or until a date:  lock until 2026-12-20)
  Downtime that also pauses allowed apps: block everything when downtime strict
  Apps written the Mac way:               block app:com.reddit.frontpage
  Stop loosening at night:                lock 22:00-07:00      (nothing that loosens can be started in those hours). Also freeze waiting timers:  lock 22:00-07:00 pause
  Wait before an app opens:               pause instagram 10s      (then it stays open 10 minutes). Longer, only on weekdays:  pause "social media" 15s for 10m when weekdays
  Try a rule for a week:                  block "games" trial 7d      (saved as: block "games" trial until 2026-12-21T17:46; it switches itself off then, and ending early still waits the delay)
  Several lines sharing a condition:      group exams when weekdays 09:00-17:00:   then indent the lines under it, e.g.   block "games"
  Check my rules for clashes:             Rules, then Tools, "Check my rules" (also shown when you save)
  Switched off for now (a # line):       # block instagram/reels
  Reels only on weekends:           block instagram/reels when weekdays
  Reels capped at 30 minutes:       limit instagram/reels 30m
  Snapchat 1 hour, weekdays only:   limit snapchat 1h when weekdays
  Five hours of games a week:       limit "games" 5h per week
  Block games after 6 hours a week: block "games" when usage "games" over 6h per week
  (a week is the last 7 days including today; "per day" is the default and can be left out)
  A wrong category on an app: open it under Find an app, then Categories. Changes wait for the AI delay.
  Risky lines (block everything, system apps, tiny limits) ask you to confirm before saving.
  20 minutes of Reels locks Instagram:   block instagram when usage instagram/reels over 20m
  No public stories:                hide public-stories
  Strict nights, but maps and clock work:
      downtime 23:00-07:00 daily
      block everything when downtime strict
      allow com.google.android.apps.maps when downtime
      allow com.google.android.deskclock when downtime
  Saturday afternoon off the leash:  unblock instagram when sat 15:00-17:00
  A name for work hours:
      define work = 09:00-17:00 weekdays
      block snapchat when work
  AI check for gambling and adult apps:  check gambling, "adult content"
  One casino-like app you allow:    uncheck gambling on com.example.casino
  Slow to remove:                   block com.reddit.frontpage when 22:00-06:00 delay 6h

THE AI CHECK
  check needs your API key (App review). The AI tags each of your apps with the categories you named (only the app's name and package go to Anthropic, as with app review). An app tagged with a checked category is blocked. Apps are tagged when you save a new category, when you press "Check apps now", and when an untagged app is opened.

LIMITS OF THIS PHONE VERSION
  Targets are apps and sections, not websites: this app can't see web addresses in a browser. The Firefox extension covers websites.
  Rules sit on top of your switches and lists; they don't replace them. "Your switches as rules" shows how today's switches read as rules.

THE SCREEN
  Every page's sections can be moved: tap "Arrange this page" at the bottom of it, or Settings, then Arrange, which also reorders the tabs.
  Today says when the local model isn't running. With an API key, checks go to Claude meanwhile. Without one, AI checks are off.
  History shows how many AI checks the local model and Claude each answered in the last 7 days, with an estimate of what the local model saved.
  If you use a local model, a notification tells you in the morning when it isn't running. Set the time, or turn it off, under the AI settings.
""".trimIndent()
}
