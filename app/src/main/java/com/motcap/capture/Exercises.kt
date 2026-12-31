package com.motcap.capture

/**
 * The exercise picker's catalogue: how each drill is grouped, where to film it from, and what
 * motcap looks at. Form recipes from the receiver join the form group under their own names.
 */
object Exercises {
    enum class Group(val title: String) {
        FORM("Form checks"),
        REPS("Reps and counts"),
        WALK("Walking"),
        NEW("Something new"),
    }

    data class Info(val drill: Drill, val group: Group, val view: CameraView, val looksAt: String)

    /** Every drill the picker offers, in order (not RECIPE, which is per recipe, nor NONE). */
    val ALL: List<Info> = listOf(
        Info(Drill.PIKE_PUSH_UP, Group.FORM, CameraView.SIDE, "Depth, lockout, hip pike, torso and forearms"),
        Info(Drill.RING_LEG_RAISE, Group.FORM, CameraView.TOWARD, "Leg height, straight knees, locked arms, no swing"),
        Info(Drill.PULL_UP, Group.REPS, CameraView.BACK, "Straight arms and even height, rep by rep"),
        Info(Drill.PUSH_UP, Group.REPS, CameraView.SIDE, "Reps, depth and elbow angles"),
        Info(Drill.RING_CIRCLES, Group.REPS, CameraView.TOWARD, "Circles, wrist smoothness, shoulder steadiness"),
        Info(Drill.TANGO_WALK, Group.WALK, CameraView.SIDE, "Hip flexion and extension, posture, steps"),
        Info(Drill.NEW_EXERCISE, Group.NEW, CameraView.SIDE, "Record it, then send it for a first look"),
    )

    fun info(drill: Drill): Info? = ALL.firstOrNull { it.drill == drill }

    /** Where to film a drill from (a recipe's own view comes first, see the picker). */
    fun suggestedView(drill: Drill): CameraView = info(drill)?.view ?: CameraView.SIDE

    fun viewOf(recipeView: String?): CameraView? = when (recipeView) {
        "side" -> CameraView.SIDE
        "toward" -> CameraView.TOWARD
        "back" -> CameraView.BACK
        else -> null
    }
}
