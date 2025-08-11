package com.github.rapid4ik.colorpickeride

import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.ui.ColorUtil
import com.intellij.ui.ColorPicker
import com.intellij.ui.JBColor
import java.awt.Color
import javax.swing.Icon

/**
 * Annotator, который:
 *  - находит new ...Color(...) выражения,
 *  - вычисляет цвет из аргументов (поддержка RGB, RGBA, int, rgb+alpha),
 *  - рисует цветной фон для аргументов и иконку в gutter,
 *  - по клику открывает ColorPicker.showDialog(...) и заменяет аргументы в соответствии с форматом.
 */
class ClientColorAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val expr = element as? PsiNewExpression ?: return
        val ref = expr.classReference?.qualifiedName ?: return
        if (!ref.endsWith("Color")) return

        val ctor = expr.resolveConstructor() ?: return
        val args = expr.argumentList?.expressions ?: return
        val argsRange = expr.argumentList?.textRange ?: return

        val color = tryComputeColor(expr, ctor, args) ?: return

        // Подсветка (фон) для аргументов + иконка в gutter
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(argsRange)
            .enforcedTextAttributes(TextAttributes(null, color, null, null, 0))
            .tooltip("Color: ${ColorUtil.toHtmlColor(color)}")
            .gutterIconRenderer(ColorGutterIconRenderer(color, expr))
            .create()
    }

    // Попытаться вычислить Color из списка аргументов (сначала — по аннотациям конструктора, затем — по эвристике)
    private fun tryComputeColor(expr: PsiNewExpression, ctor: PsiElement, args: Array<PsiExpression>): Color? {
        val annotations = (ctor as? com.intellij.psi.PsiModifierListOwner)?.modifierList?.annotations ?: emptyArray()

        // Если в кодовой базе используются специальные аннотации на конструкторе, поддерживаем их
        if (annotations.any { it.qualifiedName?.endsWith("ColorRGB") == true }) {
            if (args.size != 3) return null
            val (r, g, b) = args.map { it.constantInt() ?: return null }
            return Color(r, g, b)
        }
        if (annotations.any { it.qualifiedName?.endsWith("ColorRGBA") == true }) {
            if (args.size != 4) return null
            val (r, g, b, a) = args.map { it.constantInt() ?: return null }
            return Color(r, g, b, a)
        }
        if (annotations.any { it.qualifiedName?.endsWith("ColorInt") == true }) {
            if (args.size != 1) return null
            val v = args[0].constantInt() ?: return null
            return Color(v, true)
        }
        if (annotations.any { it.qualifiedName?.endsWith("ColorIntAlpha") == true }) {
            if (args.size != 2) return null
            val rgb = args[0].constantInt() ?: return null
            val alpha = args[1].constantInt() ?: return null
            return Color((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, alpha)
        }

        // fallback: простая эвристика по числу аргументов (работает для common cases)
        return when (args.size) {
            3 -> {
                val (r, g, b) = args.map { it.constantInt() ?: return null }
                Color(r, g, b)
            }
            4 -> {
                val (r, g, b, a) = args.map { it.constantInt() ?: return null }
                Color(r, g, b, a)
            }
            1 -> {
                val v = args[0].constantInt() ?: return null
                // интерпретируем один int как packed ARGB/RGB (используем конструктор Color(int, true))
                Color(v, true)
            }
            else -> null
        }
    }

    // Вычисление int-значения константы (возвращает null если не константа)
    private fun PsiExpression.constantInt(): Int? {
        val value = JavaPsiFacade.getInstance(project).constantEvaluationHelper.computeConstantExpression(this)
        return when (value) {
            is Int -> value
            is Number -> value.toInt()
            else -> null
        }
    }

    // Gutter icon + обработка клика
    private class ColorGutterIconRenderer(private val color: Color, private val element: PsiElement) : GutterIconRenderer() {
        override fun getIcon(): Icon = ColorIcon(12, color)
        override fun getTooltipText(): String = "Color: ${ColorUtil.toHtmlColor(color)}"
        override fun equals(other: Any?) = other is ColorGutterIconRenderer && other.color == color && other.element == element
        override fun hashCode(): Int = color.hashCode() xor element.hashCode()

        override fun getClickAction(): AnAction? {
            return object : AnAction() {
                override fun actionPerformed(e: AnActionEvent) {
                    val project = e.project ?: return
                    val editor = e.getData(CommonDataKeys.EDITOR) ?: return
                    val parent = editor.contentComponent

                    // Открываем модальный ColorPicker. После закрытия получаем Color либо null.
                    val picked = ColorPicker.showDialog(parent, "Pick color", color, true, null, true)
                    if (picked == null) return

                    // Изменяем PSI в write command (undo/redo будет корректно работать)
                    WriteCommandAction.runWriteCommandAction(project) {
                        val factory = JavaPsiFacade.getInstance(project).elementFactory
                        val exprNew = element as? PsiNewExpression ?: return@runWriteCommandAction
                        val ctor = exprNew.resolveConstructor() ?: return@runWriteCommandAction
                        val argList = exprNew.argumentList ?: return@runWriteCommandAction
                        val args = argList.expressions
                        val annotations = (ctor as? com.intellij.psi.PsiModifierListOwner)?.modifierList?.annotations ?: emptyArray()

                        when {
                            annotations.any { it.qualifiedName?.endsWith("ColorRGB") == true } || args.size == 3 -> {
                                if (args.size < 3) return@runWriteCommandAction
                                args[0].replace(factory.createExpressionFromText("${picked.red}", null))
                                args[1].replace(factory.createExpressionFromText("${picked.green}", null))
                                args[2].replace(factory.createExpressionFromText("${picked.blue}", null))
                            }
                            annotations.any { it.qualifiedName?.endsWith("ColorRGBA") == true } || args.size == 4 -> {
                                if (args.size < 4) return@runWriteCommandAction
                                args[0].replace(factory.createExpressionFromText("${picked.red}", null))
                                args[1].replace(factory.createExpressionFromText("${picked.green}", null))
                                args[2].replace(factory.createExpressionFromText("${picked.blue}", null))
                                args[3].replace(factory.createExpressionFromText("${picked.alpha}", null))
                            }
                            annotations.any { it.qualifiedName?.endsWith("ColorInt") == true } || args.size == 1 -> {
                                val argb = (picked.alpha shl 24) or (picked.red shl 16) or (picked.green shl 8) or picked.blue
                                val expr = factory.createExpressionFromText("$argb", null)
                                if (args.isEmpty()) argList.add(expr) else args[0].replace(expr)
                            }
                            annotations.any { it.qualifiedName?.endsWith("ColorIntAlpha") == true } || args.size == 2 -> {
                                val rgb = (picked.red shl 16) or (picked.green shl 8) or picked.blue
                                val alpha = picked.alpha
                                val rgbExpr = factory.createExpressionFromText("$rgb", null)
                                val alphaExpr = factory.createExpressionFromText("$alpha", null)
                                if (args.size < 2) {
                                    argList.add(rgbExpr)
                                    argList.add(alphaExpr)
                                } else {
                                    args[0].replace(rgbExpr)
                                    args[1].replace(alphaExpr)
                                }
                            }
                        }
                    } // end write
                }
            }
        }
    }

    // Простая квадратная иконка с рамкой
    private class ColorIcon(private val size: Int, private val color: Color) : Icon {
        override fun getIconWidth(): Int = size
        override fun getIconHeight(): Int = size
        override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
            g.color = color
            g.fillRect(x, y, size, size)
            g.color = JBColor.BLACK
            g.drawRect(x, y, size - 1, size - 1)
        }
    }
}
