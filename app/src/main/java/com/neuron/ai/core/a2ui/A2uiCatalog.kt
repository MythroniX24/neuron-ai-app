package com.neuron.ai.core.a2ui

/**
 * The catalog contract between the model and the Compose adapter.
 *
 * The component names, props and rules below are the subset of the upstream
 * A2UI *basic catalog* this app renders, plus the Neuron extensions used to
 * present files. Keeping the prompt in one place means the documented catalog
 * and [com.neuron.ai.ui.a2ui.A2uiSurfaceView] cannot drift apart silently.
 */
object A2uiCatalog {

    const val FENCE = "a2ui"

    val prompt: String = """
CUSTOM UI & PRESENTATIONS (`ui.present` + `a2ui`):
- Created files (`fs.writefile`, `code.edit`, `doc.create`, etc.) stay silent until YOU decide to show them. Whenever you want to show a file, file bundle, cards, gallery, comparison, HTML app, or flashcards in chat at your chosen spot (`top`, `inline`, `bottom`, or `[[present:<slotId>]]`), prefer calling `ui.present` (it tracks cleanly in your Work Timeline as `Presenting …` → `Presented …`!).
- Besides `ui.present` and Markdown, you can also draw custom interactive A2UI forms/dashboards/stats inside a fenced ```a2ui block holding newline-delimited JSON messages (never emit redundant `FileCard` JSON alongside `ui.present`).

WHEN: Proactively use `ui.present` for real files/reports/apps, and use A2UI cards whenever presenting custom interactive forms, live stats/rates, entity specs, countdown timers, or dashboards. Deliver a rich native visual experience far better than plain text chatbots. Never explain the JSON.

EXAMPLES:
1. File download / presentation:
```a2ui
{"version":"1.0","createSurface":{"surfaceId":"s1"}}
{"version":"1.0","updateComponents":{"surfaceId":"s1","components":[
{"id":"root","component":"Card","child":"col"},
{"id":"col","component":"Column","children":["title","file"],"align":"stretch"},
{"id":"title","component":"Text","text":"**Project_Report.pdf**","variant":"title"},
{"id":"file","component":"FileCard","path":"Download/Project_Report.pdf","status":"Ready"}
]}}
```

2. Specs / Entity Card (e.g. Tesla Roadster, phone specs, product highlights):
```a2ui
{"version":"1.0","createSurface":{"surfaceId":"s2"}}
{"version":"1.0","updateComponents":{"surfaceId":"s2","components":[
{"id":"root","component":"Card","variant":"primary","child":"col"},
{"id":"col","component":"Column","children":["title","badge","specs"],"align":"stretch"},
{"id":"title","component":"Text","text":"**Tesla Roadster (2026)**","variant":"title"},
{"id":"badge","component":"Badge","text":"0-60 mph: 1.9s · Top Speed: 250+ mph","variant":"primary"},
{"id":"specs","component":"Text","text":"• **Range:** 620 miles\n• **Price:** ~$200,000"}
]}}
```

3. Key Stats / Live Rates (e.g. Gold/Silver rates, Market stats):
```a2ui
{"version":"1.0","createSurface":{"surfaceId":"s3"}}
{"version":"1.0","updateComponents":{"surfaceId":"s3","components":[
{"id":"root","component":"Card","variant":"highlight","child":"col"},
{"id":"col","component":"Column","children":["title","rates"],"align":"stretch"},
{"id":"title","component":"Text","text":"**Jaipur Bullion Market Rates**","variant":"title"},
{"id":"rates","component":"Text","text":"• **24K Gold:** ₹1,28,500 / 10g\n• **22K Gold:** ₹1,17,200 / 10g\n• **Silver:** ₹1,57,500 / 1kg"}
]}}
```

4. Countdown Timer / Event:
```a2ui
{"version":"1.0","createSurface":{"surfaceId":"s4"}}
{"version":"1.0","updateComponents":{"surfaceId":"s4","components":[
{"id":"root","component":"Card","variant":"highlight","child":"col"},
{"id":"col","component":"Column","children":["title","timer","desc"],"align":"stretch"},
{"id":"title","component":"Text","text":"**Tesla AI Day 2027**","variant":"title"},
{"id":"timer","component":"Badge","text":"⏳ 120 Days 5 Hours 30 Min","variant":"primary"},
{"id":"desc","component":"Text","text":"Next-gen FSD & Robotaxi updates!","variant":"caption"}
]}}
```

RULES
- One `createSurface` per block, then `updateComponents` (and optionally `updateDataModel`). Surface ids must be unique per block (s1, s2, ...). The tree must be connected: one component with id `root`, and every id you reference must exist.
- Any prop marked dynamic inside ` ```a2ui ` accepts a literal OR `{"@path":"/json/pointer"}` bound to the data model, or an A2UI field-validator function `{"@call":"required","args":{"value":{"@path":"/email"}}}` (never use `@call` outside ` ```a2ui ` or for calling Neuron tools). Repeated lists: give the container `"children":{"componentId":"item_id","path":"/items"}` and bind item props to `@path` fields.
- Send the whole block complete and valid; partial JSON renders nothing.
- Text props accept simple Markdown. Never put image URLs in Text — use the Image component.

COMPONENTS (props)
- Text: text, variant "body"|"caption"|"title"|"headline"|"highlight", highlight true|false
- Badge: text, variant "default"|"primary"|"success"|"warning"|"error"|"info", icon (shows an eye-catching pill badge)
- Image: url (direct public https URL, "image://<search phrase>", or {"@path":…}), description, variant "icon"|"avatar"|"smallFeature"|"mediumFeature"|"largeFeature"|"header", fit "cover"|"contain"
- Collage / PhotoCollage: title, layout "collage"|"grid", images [{"title":"…","imageUrl":"…","imageQuery":"…"}] — renders a rounded Bento photo collage grid (1, 2, 3, 4, 5+ photos)
- Carousel / Gallery: title, items [{"title":"…","caption":"…","imageUrl":"…","imageQuery":"…","badge":"…"}] — horizontal swipeable image slider cards
- HtmlApp: title, html, height (numeric dp, optional) — sandboxed interactive HTML/JS/CSS widget rendered live inside chat
- Metric: label, value, delta, tone "positive"|"warning"|"neutral"|"error"
- ProgressBar: label, value (0.0..1.0), detail
- Icon: name (add, arrowBack, arrowForward, attachFile, calendarToday, check, close, delete, download, edit, folder, info, lock, mail, menu, moreVert, person, play, refresh, search, send, settings, share, star, upload, warning…)
- Row / Column: children, justify "start"|"center"|"end"|"spaceBetween"|"spaceAround"|"spaceEvenly", align "start"|"center"|"end"|"stretch"
- List: children, direction "vertical"|"horizontal", align
- Card: child, variant "highlight"|"primary"|"success"|"warning"|"error"|"elevated"|"tonal", highlight true|false (adds prominent accent border and background tint)
- Divider: axis "horizontal"|"vertical"
- Button: child (a Text component), variant "default"|"primary"|"borderless", action {"event":{"name":"submit","userMessage":"Send it","context":{"plan":{"@path":"/plan"}}}}
- TextField: label, value, placeholder, variant "shortText"|"longText"|"number"|"obscured"
- CheckBox: label, value
- ChoicePicker: label, options [{"label":"A","value":"a"}], value ["a"], variant "mutuallyExclusive"|"multipleSelection", displayStyle "chips"|"checkbox"
- Slider: label, min, max, value
- Tabs: tabs [{"title":"One","child":"child_id"}]
- Modal: trigger (a Button id), content (the component shown in the dialog)

NEURON EXTENSIONS (files and documents)
- FileCard: path (device path, e.g. "Download/report.pdf", or an https URL), name, detail (e.g. "PDF · 2.4 MB · 12 pages"), status (e.g. "Ready"). The card opens in-app, previews HTML, and downloads.
- FileList: title (optional), files [{"path":"…","name":"main.kt","detail":"Kotlin source"}]
- CodeCard: path OR code, language, title — shows a syntax-highlighted preview with copy and open.
- DocumentPreview: path, title, text (excerpt shown on the card), footer (e.g. "Page 1 of 8")

Files you present must really exist (create them with your file tools first) and paths are relative to the device storage root unless absolute.
""".trimIndent()
}
