package com.maxos.app.access

/** Avoid the system back edges and gesture navigation bar. */
object LauncherGesture {
    val actions = setOf("home_next", "home_previous", "app_drawer")

    fun points(action: String, width: Int, height: Int): Pair<Pt, Pt> {
        require(action in actions)
        val left = Pt(width * .18f, height * .53f)
        val right = Pt(width * .82f, height * .53f)
        return when (action) {
            "home_next" -> right to left
            "home_previous" -> left to right
            else -> Pt(width * .5f, height * .81f) to Pt(width * .5f, height * .22f)
        }
    }
}
