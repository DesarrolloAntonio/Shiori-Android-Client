package com.desarrollodroide.pagekeeper.ui.feed.item

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.desarrollodroide.pagekeeper.ui.theme.keyedColors
import androidx.compose.ui.unit.dp
import com.desarrollodroide.model.Tag

/**
 * Tags rendered as M3 assist chips rather than hand-rolled rounded [Text] blocks — chips bring the
 * correct touch target, state layers and ripple for free.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClickableCategoriesView(
    uniqueCategories: List<Tag>,
    onClickCategory: (Tag) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        // The card reserves exactly one chip row. Wrapping onto a second would push the card past
        // its neighbours in the grid row, which is the raggedness this is meant to avoid.
        maxLines = 1,
    ) {
        uniqueCategories.forEach { category ->
            // Each tag in its own colour, the same one it has everywhere else in the app.
            val colors = keyedColors(category.name)
            AssistChip(
                onClick = { onClickCategory(category) },
                // A tag typed here has no id until its bookmark uploads: nothing to filter by yet.
                enabled = category.id > 0,
                label = { Text(category.name, fontWeight = FontWeight.Bold) },
                shape = MaterialTheme.shapes.small,
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = colors.container,
                    labelColor = colors.content,
                    disabledContainerColor = colors.container,
                    disabledLabelColor = colors.content,
                ),
                border = null,
            )
        }
    }
}
