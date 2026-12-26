package com.desarrollodroide.pagekeeper.ui.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Comfortable reading width for a single column of content. */
val ContentMaxWidth: Dp = 560.dp

/** Forms want to be narrower still; a full width text field on a tablet looks broken. */
val FormMaxWidth: Dp = 460.dp

/**
 * Whether the login form should sit beside its branding rather than underneath it.
 *
 * Stacked, the form needs about 370dp under the hero to show the Sign in button, and the hero
 * shrinks from 360dp to 200dp to make room, so stacked fits from roughly 570dp of height. Below
 * 640dp it fits only with the hero squeezed, and a landscape tablet (540dp to 600dp) looks better
 * with the hero as a panel beside the form than as a strip above it.
 *
 * Beside, the tallest column is the form, and the window pays for it out of the width it already
 * had going spare: at 960dp wide the form is capped at 460dp and the rest of the row is the hero.
 *
 * Takes measurements rather than a window size class so the decision follows the space this
 * composable actually got, and so a test can make it without a window.
 */
fun shouldPlaceBrandingBeside(availableWidth: Dp, availableHeight: Dp): Boolean =
    availableWidth >= BrandingBesideMinWidth && availableHeight < BrandingBesideMaxHeight

/** Below this there is not enough width for two columns that are both worth reading. */
val BrandingBesideMinWidth: Dp = 600.dp

/** At or above this the stacked layout fits, and stacked is the better looking of the two. */
val BrandingBesideMaxHeight: Dp = 640.dp

/**
 * Whether a form should run in two columns rather than one tall one.
 *
 * A tablet in landscape is about 960dp wide and 540dp tall. The bookmark editor's single capped
 * column used 460dp of that width and left the rest blank, and still did not fit: Tags was cut in
 * half by the save bar and its suggestions were off screen entirely. Two columns spend the width
 * the window actually has instead of the height it does not.
 *
 * The width floor is two columns' worth side by side plus the gap between them; below it the two
 * would each be narrower than a phone.
 *
 * Both arguments are the space the form is actually given, not the size of the window: the app
 * bar, the pinned save bar and the insets come off first. An unfolded foldable is 883dp tall and
 * hands the form 615dp of it, which is why it splits too — and it should, because the add form
 * with its three switches wants about 650dp in one column.
 */
fun shouldSplitFormIntoTwoColumns(availableWidth: Dp, availableHeight: Dp): Boolean =
    availableWidth >= TwoColumnFormMinWidth && availableHeight < TwoColumnFormMaxHeight

/** Two readable columns and a gap. Below this, one column is the better use of the space. */
val TwoColumnFormMinWidth: Dp = 720.dp

/** At or above this the single column fits, and one column is easier to fill in than two. */
val TwoColumnFormMaxHeight: Dp = 640.dp
