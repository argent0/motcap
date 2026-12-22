package com.motcap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.analysis.FormRecipe
import com.motcap.capture.CameraView
import com.motcap.capture.Drill
import com.motcap.capture.Exercises

/** One exercise the picker offers: a built-in drill, or a form recipe from the receiver. */
data class ExerciseChoice(val drill: Drill, val recipe: FormRecipe? = null) {
    val label: String get() = recipe?.name ?: drill.label
    val group: Exercises.Group get() = if (recipe != null) Exercises.Group.FORM else Exercises.info(drill)?.group ?: Exercises.Group.NEW
    val looksAt: String get() = recipe?.let { "Your recipe · rev ${it.rev}" } ?: Exercises.info(drill)?.looksAt.orEmpty()
    val suggestedView: CameraView get() = Exercises.viewOf(recipe?.view) ?: Exercises.suggestedView(drill)

    companion object {
        /**
         * Built-ins in catalogue order, then each form recipe on the phone. New exercise needs the
         * receiver and the agent loop, so only the developer build offers it.
         */
        fun all(recipes: List<FormRecipe>): List<ExerciseChoice> =
            Exercises.ALL.filter { it.drill != Drill.NEW_EXERCISE || com.motcap.upload.SendFeature.AVAILABLE }
                .map { ExerciseChoice(it.drill) } + recipes.map { ExerciseChoice(Drill.RECIPE, it) }

        fun of(drill: Drill, recipeId: String?, recipes: List<FormRecipe>): ExerciseChoice =
            ExerciseChoice(drill, if (drill == Drill.RECIPE) recipes.firstOrNull { it.id == recipeId } else null)
    }
}

private val ACCENT = Color(0xFFFFD54F)

/**
 * The exercise list as a bottom sheet, grouped (form checks first), with where to put the camera
 * underneath. Tapping an exercise selects it and moves the camera position to its suggestion;
 * [confirm] closes the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseSheet(
    choices: List<ExerciseChoice>,
    selected: ExerciseChoice,
    view: CameraView,
    onPick: (ExerciseChoice) -> Unit,
    onView: (CameraView) -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = "Done",
    onConfirm: () -> Unit = onDismiss,
    header: String = "Exercise",
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = Color(0xFF161616)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Text(header, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                for (group in Exercises.Group.entries) {
                    val inGroup = choices.filter { it.group == group }
                    if (inGroup.isEmpty()) continue
                    Text(
                        group.title.uppercase(), color = Color.Gray, fontSize = 11.sp, letterSpacing = 1.sp,
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                    )
                    for (c in inGroup) ExerciseRow(c, c == selected) { onPick(c) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Camera position", color = Color.Gray, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                CameraView.entries.forEachIndexed { i, v ->
                    SegmentedButton(
                        selected = v == view, onClick = { onView(v) },
                        shape = SegmentedButtonDefaults.itemShape(i, CameraView.entries.size),
                    ) { Text(v.label + if (v == selected.suggestedView) " ★" else "", fontSize = 13.sp) }
                }
            }
            Text(
                "★ suggested for ${selected.label}", color = Color.Gray, fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onConfirm, modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = ACCENT, contentColor = Color.Black),
            ) { Text(confirmLabel, fontWeight = FontWeight.SemiBold) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ExerciseRow(c: ExerciseChoice, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF2C2A1E) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                c.label, color = if (selected) ACCENT else Color.White, fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            if (c.looksAt.isNotEmpty()) Text(c.looksAt, color = Color.Gray, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text(c.suggestedView.label.lowercase(), color = Color(0xFF8A8A8A), fontSize = 12.sp)
        if (selected) Text("  ✓", color = ACCENT, fontSize = 16.sp)
    }
}

/** Two or more options side by side, the chosen one filled; for Analyze/Capture and Video/Photo. */
@Composable
fun <T> PillToggle(items: List<T>, selected: T, label: (T) -> String, enabled: Boolean = true, onPick: (T) -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (item in items) {
            val on = item == selected
            Text(
                label(item),
                color = if (on) Color.Black else Color.White,
                fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(if (on) ACCENT else Color.Transparent)
                    .clickable(enabled = enabled) { onPick(item) }
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
    }
}
