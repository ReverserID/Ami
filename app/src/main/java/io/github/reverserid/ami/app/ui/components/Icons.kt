package io.github.reverserid.ami.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Hand-authored geometric vector icons on a 24x24 grid.
 * Single-color black fill/stroke so MIUIX Icon and NavigationBarItem tint them cleanly in light and dark themes.
 */
object DxIcons {

    /** Pulse / activity status icon. */
    val Status: ImageVector by lazy {
        strokedIcon("DxStatus", strokeWidth = 2f) {
            moveTo(2.5f, 12f)
            lineTo(7f, 12f)
            lineTo(9.5f, 5f)
            lineTo(14.5f, 19f)
            lineTo(17f, 12f)
            lineTo(21.5f, 12f)
        }
    }

    /** Crosshair / target icon. */
    val Targets: ImageVector by lazy {
        ImageVector.Builder(
            name = "DxTargets",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Outer ring
                moveTo(12f, 4.5f)
                curveTo(16.14f, 4.5f, 19.5f, 7.86f, 19.5f, 12f)
                curveTo(19.5f, 16.14f, 16.14f, 19.5f, 12f, 19.5f)
                curveTo(7.86f, 19.5f, 4.5f, 16.14f, 4.5f, 12f)
                curveTo(4.5f, 7.86f, 7.86f, 4.5f, 12f, 4.5f)
                close()
                // Crosshair ticks
                moveTo(12f, 2.5f)
                verticalLineTo(6f)
                moveTo(12f, 18f)
                verticalLineTo(21.5f)
                moveTo(2.5f, 12f)
                horizontalLineTo(6f)
                moveTo(18f, 12f)
                horizontalLineTo(21.5f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 9.5f)
                curveTo(13.38f, 9.5f, 14.5f, 10.62f, 14.5f, 12f)
                curveTo(14.5f, 13.38f, 13.38f, 14.5f, 12f, 14.5f)
                curveTo(10.62f, 14.5f, 9.5f, 13.38f, 9.5f, 12f)
                curveTo(9.5f, 10.62f, 10.62f, 9.5f, 12f, 9.5f)
                close()
            }
        }.build()
    }

    /** Terminal / console prompt icon. */
    val Console: ImageVector by lazy {
        ImageVector.Builder(
            name = "DxConsole",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Rounded terminal frame
                moveTo(5.5f, 4.5f)
                horizontalLineTo(18.5f)
                curveTo(19.88f, 4.5f, 21f, 5.62f, 21f, 7f)
                verticalLineTo(17f)
                curveTo(21f, 18.38f, 19.88f, 19.5f, 18.5f, 19.5f)
                horizontalLineTo(5.5f)
                curveTo(4.12f, 19.5f, 3f, 18.38f, 3f, 17f)
                verticalLineTo(7f)
                curveTo(3f, 5.62f, 4.12f, 4.5f, 5.5f, 4.5f)
                close()
                // Chevron '>'
                moveTo(7.2f, 9.5f)
                lineTo(10.6f, 12.5f)
                lineTo(7.2f, 15.5f)
                // Underscore '_'
                moveTo(13f, 15.5f)
                horizontalLineTo(16.8f)
            }
        }.build()
    }

    /** Geometric settings gear icon. */
    val Settings: ImageVector by lazy {
        ImageVector.Builder(
            name = "DxSettings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 8.5f)
                curveTo(13.93f, 8.5f, 15.5f, 10.07f, 15.5f, 12f)
                curveTo(15.5f, 13.93f, 13.93f, 15.5f, 12f, 15.5f)
                curveTo(10.07f, 15.5f, 8.5f, 13.93f, 8.5f, 12f)
                curveTo(8.5f, 10.07f, 10.07f, 8.5f, 12f, 8.5f)
                close()

                moveTo(19.4f, 15f)
                curveTo(19.15f, 15.45f, 19.22f, 16f, 19.58f, 16.37f)
                lineTo(19.68f, 16.47f)
                curveTo(19.98f, 16.77f, 20.15f, 17.18f, 20.15f, 17.6f)
                curveTo(20.15f, 18.03f, 19.98f, 18.43f, 19.68f, 18.73f)
                curveTo(19.38f, 19.03f, 18.98f, 19.2f, 18.55f, 19.2f)
                curveTo(18.12f, 19.2f, 17.72f, 19.03f, 17.42f, 18.73f)
                lineTo(17.32f, 18.63f)
                curveTo(16.95f, 18.27f, 16.4f, 18.2f, 15.95f, 18.45f)
                curveTo(15.52f, 18.69f, 15.25f, 19.14f, 15.25f, 19.63f)
                verticalLineTo(19.9f)
                curveTo(15.25f, 20.8f, 14.52f, 21.5f, 13.62f, 21.5f)
                lineTo(10.38f, 21.5f)
                curveTo(9.48f, 21.5f, 8.75f, 20.8f, 8.75f, 19.9f)
                verticalLineTo(19.75f)
                curveTo(8.75f, 19.25f, 8.45f, 18.8f, 7.98f, 18.58f)
                curveTo(7.52f, 18.35f, 6.97f, 18.43f, 6.62f, 18.8f)
                lineTo(6.52f, 18.9f)
                curveTo(6.22f, 19.2f, 5.82f, 19.37f, 5.4f, 19.37f)
                curveTo(4.97f, 19.37f, 4.57f, 19.2f, 4.27f, 18.9f)
                curveTo(3.97f, 18.6f, 3.8f, 18.2f, 3.8f, 17.77f)
                curveTo(3.8f, 17.35f, 3.97f, 16.95f, 4.27f, 16.65f)
                lineTo(4.37f, 16.55f)
                curveTo(4.73f, 16.18f, 4.8f, 15.63f, 4.55f, 15.18f)
                curveTo(4.31f, 14.74f, 3.86f, 14.47f, 3.37f, 14.47f)
                horizontalLineTo(3.1f)
                curveTo(2.2f, 14.47f, 1.5f, 13.74f, 1.5f, 12.84f)
                verticalLineTo(11.16f)
                curveTo(1.5f, 10.26f, 2.2f, 9.53f, 3.1f, 9.53f)
                horizontalLineTo(3.25f)
                curveTo(3.75f, 9.53f, 4.2f, 9.23f, 4.42f, 8.76f)
                curveTo(4.65f, 8.3f, 4.57f, 7.75f, 4.2f, 7.4f)
                lineTo(4.1f, 7.3f)
                curveTo(3.8f, 7f, 3.63f, 6.6f, 3.63f, 6.17f)
                curveTo(3.63f, 5.75f, 3.8f, 5.35f, 4.1f, 5.05f)
                curveTo(4.4f, 4.75f, 4.8f, 4.58f, 5.23f, 4.58f)
                curveTo(5.65f, 4.58f, 6.05f, 4.75f, 6.35f, 5.05f)
                lineTo(6.45f, 5.15f)
                curveTo(6.82f, 5.52f, 7.37f, 5.6f, 7.82f, 5.35f)
                curveTo(8.26f, 5.11f, 8.53f, 4.66f, 8.53f, 4.17f)
                verticalLineTo(3.9f)
                curveTo(8.53f, 3f, 9.26f, 2.3f, 10.16f, 2.3f)
                lineTo(13.84f, 2.3f)
                curveTo(14.74f, 2.3f, 15.47f, 3f, 15.47f, 3.9f)
                verticalLineTo(4.17f)
                curveTo(15.47f, 4.66f, 15.74f, 5.11f, 16.18f, 5.35f)
                curveTo(16.63f, 5.6f, 17.18f, 5.52f, 17.55f, 5.15f)
                lineTo(17.65f, 5.05f)
                curveTo(17.95f, 4.75f, 18.35f, 4.58f, 18.77f, 4.58f)
                curveTo(19.2f, 4.58f, 19.6f, 4.75f, 19.9f, 5.05f)
                curveTo(20.2f, 5.35f, 20.37f, 5.75f, 20.37f, 6.17f)
                curveTo(20.37f, 6.6f, 20.2f, 7f, 19.9f, 7.3f)
                lineTo(19.8f, 7.4f)
                curveTo(19.43f, 7.77f, 19.35f, 8.32f, 19.6f, 8.77f)
                curveTo(19.84f, 9.21f, 20.29f, 9.48f, 20.78f, 9.48f)
                horizontalLineTo(21f)
                curveTo(21f, 10.26f, 21f, 13.74f, 21f, 14.52f)
                horizontalLineTo(20.78f)
                curveTo(20.29f, 14.52f, 19.84f, 14.79f, 19.4f, 15f)
                close()
            }
        }.build()
    }

    /** Circular refresh arrow icon. */
    val Refresh: ImageVector by lazy {
        strokedIcon("DxRefresh", strokeWidth = 2f) {
            moveTo(20f, 12f)
            curveTo(20f, 16.42f, 16.42f, 20f, 12f, 20f)
            curveTo(7.58f, 20f, 4f, 16.42f, 4f, 12f)
            curveTo(4f, 7.58f, 7.58f, 4f, 12f, 4f)
            curveTo(14.2f, 4f, 16.2f, 4.9f, 17.65f, 6.35f)
            moveTo(17.65f, 2.8f)
            verticalLineTo(6.8f)
            horizontalLineTo(13.65f)
        }
    }

    /** Copy to clipboard icon. */
    val Copy: ImageVector by lazy {
        strokedIcon("DxCopy", strokeWidth = 1.9f) {
            moveTo(9f, 9f)
            horizontalLineTo(18f)
            curveTo(19.1f, 9f, 20f, 9.9f, 20f, 11f)
            verticalLineTo(19f)
            curveTo(20f, 20.1f, 19.1f, 21f, 18f, 21f)
            horizontalLineTo(9f)
            curveTo(7.9f, 21f, 7f, 20.1f, 7f, 19f)
            verticalLineTo(11f)
            curveTo(7f, 9.9f, 7.9f, 9f, 9f, 9f)
            close()
            moveTo(15f, 7f)
            verticalLineTo(5f)
            curveTo(15f, 3.9f, 14.1f, 3f, 13f, 3f)
            horizontalLineTo(5f)
            curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f)
            verticalLineTo(13f)
            curveTo(3f, 14.1f, 3.9f, 15f, 5f, 15f)
            horizontalLineTo(7f)
        }
    }

    /** Visible eye icon. */
    val Eye: ImageVector by lazy {
        strokedIcon("DxEye", strokeWidth = 1.9f) {
            moveTo(2.5f, 12f)
            curveTo(4.5f, 7.5f, 8f, 5.5f, 12f, 5.5f)
            curveTo(16f, 5.5f, 19.5f, 7.5f, 21.5f, 12f)
            curveTo(19.5f, 16.5f, 16f, 18.5f, 12f, 18.5f)
            curveTo(8f, 18.5f, 4.5f, 16.5f, 2.5f, 12f)
            close()
            moveTo(12f, 9f)
            curveTo(13.66f, 9f, 15f, 10.34f, 15f, 12f)
            curveTo(15f, 13.66f, 13.66f, 15f, 12f, 15f)
            curveTo(10.34f, 15f, 9f, 13.66f, 9f, 12f)
            curveTo(9f, 10.34f, 10.34f, 9f, 12f, 9f)
            close()
        }
    }

    /** Hidden eye-off icon. */
    val EyeOff: ImageVector by lazy {
        strokedIcon("DxEyeOff", strokeWidth = 1.9f) {
            moveTo(3f, 3f)
            lineTo(21f, 21f)
            moveTo(10.6f, 5.7f)
            curveTo(11.06f, 5.57f, 11.52f, 5.5f, 12f, 5.5f)
            curveTo(16f, 5.5f, 19.5f, 7.5f, 21.5f, 12f)
            curveTo(20.8f, 13.55f, 19.88f, 14.8f, 18.8f, 15.8f)
            moveTo(6.4f, 6.8f)
            curveTo(4.8f, 8f, 3.4f, 9.7f, 2.5f, 12f)
            curveTo(4.5f, 16.5f, 8f, 18.5f, 12f, 18.5f)
            curveTo(13.5f, 18.5f, 14.9f, 18.18f, 16.15f, 17.58f)
        }
    }

    /** Close / remove X icon. */
    val Close: ImageVector by lazy {
        strokedIcon("DxClose", strokeWidth = 2.1f) {
            moveTo(6.5f, 6.5f)
            lineTo(17.5f, 17.5f)
            moveTo(17.5f, 6.5f)
            lineTo(6.5f, 17.5f)
        }
    }

    /** Trash / clear icon. */
    val Trash: ImageVector by lazy {
        strokedIcon("DxTrash", strokeWidth = 1.9f) {
            moveTo(4f, 6.5f)
            horizontalLineTo(20f)
            moveTo(9.5f, 6.5f)
            verticalLineTo(4f)
            horizontalLineTo(14.5f)
            verticalLineTo(6.5f)
            moveTo(6.5f, 6.5f)
            lineTo(7.5f, 19.5f)
            curveTo(7.55f, 20.3f, 8.2f, 21f, 9f, 21f)
            horizontalLineTo(15f)
            curveTo(15.8f, 21f, 16.45f, 20.3f, 16.5f, 19.5f)
            lineTo(17.5f, 6.5f)
        }
    }

    /** Pause icon. */
    val Pause: ImageVector by lazy {
        ImageVector.Builder(
            name = "DxPause",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 5f)
                horizontalLineTo(9.5f)
                curveTo(10.05f, 5f, 10.5f, 5.45f, 10.5f, 6f)
                verticalLineTo(18f)
                curveTo(10.5f, 18.55f, 10.05f, 19f, 9.5f, 19f)
                horizontalLineTo(7f)
                curveTo(6.45f, 19f, 6f, 18.55f, 6f, 18f)
                verticalLineTo(6f)
                curveTo(6f, 5.45f, 6.45f, 5f, 7f, 5f)
                close()
                moveTo(14.5f, 5f)
                horizontalLineTo(17f)
                curveTo(17.55f, 5f, 18f, 5.45f, 18f, 6f)
                verticalLineTo(18f)
                curveTo(18f, 18.55f, 17.55f, 19f, 17f, 19f)
                horizontalLineTo(14.5f)
                curveTo(13.95f, 19f, 13.5f, 18.55f, 13.5f, 18f)
                verticalLineTo(6f)
                curveTo(13.5f, 5.45f, 13.95f, 5f, 14.5f, 5f)
                close()
            }
        }.build()
    }

    /** Play / resume icon. */
    val Play: ImageVector by lazy {
        ImageVector.Builder(
            name = "DxPlay",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(8f, 5.2f)
                curveTo(8f, 4.4f, 8.85f, 3.9f, 9.55f, 4.3f)
                lineTo(19f, 11.1f)
                curveTo(19.65f, 11.55f, 19.65f, 12.45f, 19f, 12.9f)
                lineTo(9.55f, 19.7f)
                curveTo(8.85f, 20.1f, 8f, 19.6f, 8f, 18.8f)
                close()
            }
        }.build()
    }

    /** Add / plus icon. */
    val Add: ImageVector by lazy {
        strokedIcon("DxAdd", strokeWidth = 2.2f) {
            moveTo(12f, 5f)
            lineTo(12f, 19f)
            moveTo(5f, 12f)
            lineTo(19f, 12f)
        }
    }

    /** Chevron down icon. */
    val ChevronDown: ImageVector by lazy {
        strokedIcon("DxChevronDown", strokeWidth = 2.1f) {
            moveTo(6.5f, 9.5f)
            lineTo(12f, 15f)
            lineTo(17.5f, 9.5f)
        }
    }

    /** Chevron up icon. */
    val ChevronUp: ImageVector by lazy {
        strokedIcon("DxChevronUp", strokeWidth = 2.1f) {
            moveTo(6.5f, 14.5f)
            lineTo(12f, 9f)
            lineTo(17.5f, 14.5f)
        }
    }

    /** Checkmark icon. */
    val Check: ImageVector by lazy {
        strokedIcon("DxCheck", strokeWidth = 2.2f) {
            moveTo(5f, 12.5f)
            lineTo(9.8f, 17f)
            lineTo(19f, 7.5f)
        }
    }

    private fun strokedIcon(
        name: String,
        strokeWidth: Float,
        block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }.build()
}
