package com.example.ui.navigation

object NavRoutes {
    const val HOME = "home"
    const val FILES = "files"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val PROCESSING_HISTORY = "processing_history"
    const val VIEWER_BASE = "viewer"
    const val VIEWER_ARG_ID = "documentId"
    const val VIEWER_ARG_PAGE = "initialPage"
    const val VIEWER = "$VIEWER_BASE/{$VIEWER_ARG_ID}?page={$VIEWER_ARG_PAGE}"

    fun viewerRoute(documentId: String, initialPage: Int = 1): String =
        "$VIEWER_BASE/$documentId?page=$initialPage"
}
