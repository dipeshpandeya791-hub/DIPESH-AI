package com.dipesh.ai

data class Feature(val category: String, val icon: String, val title: String, val desc: String, val route: String? = null)

/** Everything the app can do, grouped for the holographic features overlay. Routes open the matching screen. */
object FeatureCatalog {
    val routes = setOf("home", "chat", "control", "settings", "camera", "studio/agent", "studio/website", "studio/video", "studio/videomaker",
        "studio/api", "studio/tasks", "studio/offline", "studio/library")

    val all = listOf(
        Feature("Talk & listen", "🎙", "Voice chat", "Talk hands-free; say \"Hey Dipesh\" while the mic is on", "chat"),
        Feature("Talk & listen", "⚡", "Offline smart skills", "Say: what is 15% of 2400, convert 5 km to miles, set a timer for 10 minutes, I spent 500 on lunch, good morning (daily briefing), battery level", "chat"),
        Feature("Talk & listen", "🛒", "Voice shopping list", "Say: add milk and rice to my shopping list, what is on my shopping list, remove milk", "chat"),
        Feature("Talk & listen", "🎲", "Fun & games", "Say: flip a coin, roll a dice, pick between pizza or burger, tell me a joke", "chat"),
        Feature("Talk & listen", "🏆", "Yeti levels & badges", "Earn XP, a daily streak and badges for finishing tasks, focus sessions and using the assistant", "chat"),
        Feature("Talk & listen", "🎯", "Focus mode", "Say: start focus 25 minutes. The Yeti sits quietly and celebrates when you finish", "chat"),
        Feature("Talk & listen", "⚡", "Speaks while it writes", "Starts talking after the first sentence instead of waiting for the whole answer; thinks lightly for quick questions and deeper for hard ones", "settings"),
        Feature("Talk & listen", "💬", "Instant small talk", "Hello, thanks, good night, how are you and who are you are answered at once in English, Nepali or Hindi, even offline", "chat"),
        Feature("Talk & listen", "💙", "Mood journal", "Tap how you feel on Home or just tell it; ask \"how was my mood this week?\". Private, stays on the phone", "home"),
        Feature("Talk & listen", "🗣", "Natural Gemini voices", "30 human-sounding voices with emotional delivery; falls back to the phone voice", "settings"),
        Feature("Talk & listen", "🐾", "Floating Yeti pet", "A tiny animated Yeti on your screen: tap to talk, drag to move, it sleeps and wakes", "settings"),
        Feature("Talk & listen", "🌍", "Languages & voices", "Any language your phone's speech engine has, with voices per situation", "settings"),
        Feature("See & understand", "📷", "Camera vision", "Point the camera and ask what you see", "camera"),
        Feature("See & understand", "🖥", "Screen reading", "Understand what is on your screen (with your consent)", "control"),
        Feature("Control the phone", "📱", "Apps & settings", "Open apps, flashlight, volume, alarms", "control"),
        Feature("Control the phone", "📞", "Calls & messages", "Call, text and WhatsApp after you approve", "control"),
        Feature("Control the phone", "📂", "Files", "Find, open and organise files", "control"),
        Feature("Control the phone", "⌨", "Auto-typing", "Type lines into the app on screen after you approve", "chat"),
        Feature("Build & code", "🤖", "Agent Builder", "Generate a Python agent project with safety built in", "studio/agent"),
        Feature("Build & code", "🌐", "Website Studio", "HTML, CSS and JavaScript sites, exported as ZIP", "studio/website"),
        Feature("Build & code", "🎬", "Video templates", "Remotion, FFmpeg and MoviePy projects", "studio/video"),
        Feature("Build & code", "🎞", "Video Maker", "Make a 9:16 slideshow video on the phone", "studio/videomaker"),
        Feature("Build & code", "💻", "Coding agent", "Run Termux commands and JavaScript with approval", "chat"),
        Feature("Build & code", "🐙", "GitHub", "Pull repos, commit, open pull requests, read build logs", "chat"),
        Feature("Smart devices", "📺", "TVs & smart plugs", "Roku, Android TV, Tasmota, Shelly, WLED, Home Assistant", "chat"),
        Feature("Smart devices", "🖧", "Computers", "Wake-on-LAN and SSH commands via Termux", "chat"),
        Feature("Smart devices", "📊", "Excel files", "Create real .xlsx spreadsheets with formulas", "chat"),
        Feature("Knowledge & tools", "🛰", "Free API Hub", "Weather, currency, countries, holidays, Wikipedia and more", "studio/api"),
        Feature("Knowledge & tools", "✅", "Tasks", "To-do list with CSV export and backup", "studio/tasks"),
        Feature("Knowledge & tools", "🧮", "Offline utilities", "Calculator, converter, passwords, text and dates", "studio/offline"),
        Feature("Knowledge & tools", "🗂", "Project Library", "Saved projects and ZIP export", "studio/library"),
        Feature("Knowledge & tools", "🧠", "Memory & settings", "Facts it remembers, AI provider, floating widget", "settings")
    )

    val categories: List<String> get() = all.map { it.category }.distinct()
}
