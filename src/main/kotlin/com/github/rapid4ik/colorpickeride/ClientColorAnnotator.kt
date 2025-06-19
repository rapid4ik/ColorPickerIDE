package com.github.rapid4ik.colorpickeride

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.ui.ColorUtil
import java.awt.Color
import javax.swing.Icon

class ClientColorAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expr = element as? PsiNewExpression ?: return
        val ref = expr.classReference?.qualifiedName ?: return
        if (!ref.endsWith("Color")) return

        val ctor = expr.resolveConstructor() ?: return
        val annotations = ctor.modifierList?.annotations ?: return
        val args = expr.argumentList?.expressions ?: return
        val argsRange = expr.argumentList?.textRange ?: return

        val color = when {
            annotations.any { it.qualifiedName?.endsWith("ColorRGB") == true } -> {
                if (args.size != 3) return
                val (r, g, b) = args.map { it.constantInt() ?: return }
                Color(r, g, b)
            }

            annotations.any { it.qualifiedName?.endsWith("ColorRGBA") == true } -> {
                if (args.size != 4) return
                val (r, g, b, a) = args.map { it.constantInt() ?: return }
                Color(r, g, b, a)
            }

            annotations.any { it.qualifiedName?.endsWith("ColorInt") == true } -> {
                if (args.size != 1) return
                Color(args[0].constantInt() ?: return, true)
            }

            annotations.any { it.qualifiedName?.endsWith("ColorIntAlpha") == true } -> {
                if (args.size != 2) return
                val colorInt = args[0].constantInt() ?: return
                val alpha = args[1].constantInt() ?: return
                Color(colorInt, colorInt, colorInt, alpha)
            }

            else -> return
        }

        // Подсветка только аргументов
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(argsRange)
            .enforcedTextAttributes(TextAttributes(null, color, null, null, 0))
            .tooltip("Color: ${ColorUtil.toHtmlColor(color)}")
            .gutterIconRenderer(ColorGutterIconRenderer(color))
            .create()
    }

    private fun PsiExpression.constantInt(): Int? {
        val value = JavaPsiFacade.getInstance(project).constantEvaluationHelper.computeConstantExpression(this)
        return value as? Int
    }

    // Отображение цветного квадрата в гуттере
    private class ColorGutterIconRenderer(private val color: Color) : GutterIconRenderer() {
        override fun getIcon(): Icon = ColorIcon(12, color)
        override fun getTooltipText(): String = "Color: ${ColorUtil.toHtmlColor(color)}"
        override fun equals(other: Any?) = other is ColorGutterIconRenderer && other.color == color
        override fun hashCode(): Int = color.hashCode()
    }

    // Простая иконка цвета
    private class ColorIcon(private val size: Int, private val color: Color) : Icon {
        override fun getIconWidth(): Int = size
        override fun getIconHeight(): Int = size
        override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
            g.color = color
            g.fillRect(x, y, size, size)
            g.color = Color.BLACK
            g.drawRect(x, y, size - 1, size - 1)
        }
    }
}
