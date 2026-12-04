package com.playtimebd

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class PlayTimeFlixPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(PlayTimeFlixProvider())
    }
}
