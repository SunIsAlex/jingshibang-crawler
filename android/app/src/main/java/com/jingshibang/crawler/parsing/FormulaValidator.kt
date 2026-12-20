package com.jingshibang.crawler.parsing

import kotlin.math.min

enum class IssueSeverity {
    ERROR,
    WARNING,
}

data class FormulaIssue(
    val code: String,
    val message: String,
    val severity: IssueSeverity = IssueSeverity.ERROR,
)

data class FormulaValidationResult(
    val valid: Boolean,
    val confidencePenalty: Double,
    val issues: List<FormulaIssue>,
)

class FormulaValidator {
    private val mathEnvRegex = Regex("""\\(begin|end)\{(cases|matrix|pmatrix|bmatrix|aligned|align)\}""")
    private val leftRegex = Regex("""\\left\b""")
    private val rightRegex = Regex("""\\right\b""")
    private val fracCmdRegex = Regex("""\\(frac|dfrac|tfrac)\b""")
    private val fracArgsRegex = Regex("""^\s*\{[^{}]*(?:\{[^{}]*\}[^{}]*)*\}\s*\{""")
    private val sqrtCmdRegex = Regex("""\\sqrt(?:\[[^\]]+\])?""")
    private val sqrtArgsRegex = Regex("""^\s*\{""")
    private val fracPresentRegex = Regex("""\\(?:d?frac|tfrac)\b""")

    private fun countUnescaped(input: String, ch: Char): Int {
        var count = 0
        for (i in input.indices) {
            if (input[i] == ch && (i == 0 || input[i - 1] != '\\')) {
                count += 1
            }
        }
        return count
    }

    private fun balancedBraces(input: String): Boolean {
        var depth = 0
        for (i in input.indices) {
            val prev = if (i > 0) input[i - 1] else '\u0000'
            if (input[i] == '{' && prev != '\\') depth += 1
            if (input[i] == '}' && prev != '\\') depth -= 1
            if (depth < 0) return false
        }
        return depth == 0
    }

    private fun validateEnvironments(input: String): Boolean {
        val stack = ArrayDeque<String>()
        for (match in mathEnvRegex.findAll(input)) {
            val action = match.groupValues[1]
            val env = match.groupValues[2]
            if (action == "begin") {
                stack.addLast(env)
            } else {
                if (stack.isEmpty() || stack.removeLast() != env) return false
            }
        }
        return stack.isEmpty()
    }

    fun validate(
        markdown: String,
        hasRadical: Boolean = false,
        hasFractionBar: Boolean = false,
    ): FormulaValidationResult {
        val issues = mutableListOf<FormulaIssue>()
        fun add(code: String, message: String, severity: IssueSeverity = IssueSeverity.ERROR) {
            issues.add(FormulaIssue(code, message, severity))
        }

        if (countUnescaped(markdown, '$') % 2 != 0) {
            add("unpaired-dollar", "数学公式的 $ 分隔符未配对")
        }
        if (!balancedBraces(markdown)) {
            add("unbalanced-braces", "LaTeX 花括号未配对")
        }
        if (leftRegex.findAll(markdown).count() != rightRegex.findAll(markdown).count()) {
            add("unpaired-left-right", "\\left 与 \\right 数量不一致")
        }
        if (!validateEnvironments(markdown)) {
            add("unbalanced-environment", "LaTeX begin/end 环境未正确嵌套")
        }

        for (command in fracCmdRegex.findAll(markdown)) {
            val tail = markdown.substring(command.range.last + 1)
            if (!fracArgsRegex.containsMatchIn(tail)) {
                add("invalid-frac", "${command.value} 缺少明确的两个花括号参数")
            }
        }
        for (command in sqrtCmdRegex.findAll(markdown)) {
            val tail = markdown.substring(command.range.last + 1)
            if (!sqrtArgsRegex.containsMatchIn(tail)) {
                add("invalid-sqrt", "\\sqrt 缺少明确的花括号作用范围")
            }
        }

        if (hasRadical && !markdown.contains("\\sqrt")) {
            add("missing-radical", "图像疑似含根号，但转录结果没有 \\sqrt", IssueSeverity.WARNING)
        }
        if (hasFractionBar && !fracPresentRegex.containsMatchIn(markdown)) {
            add("missing-fraction", "图像疑似含分式横线，但转录结果没有 \\frac", IssueSeverity.WARNING)
        }

        val rawPenalty = issues.sumOf { if (it.severity == IssueSeverity.ERROR) 0.15 else 0.08 }
        val confidencePenalty = min(0.6, rawPenalty)
        return FormulaValidationResult(
            valid = issues.none { it.severity == IssueSeverity.ERROR },
            confidencePenalty = confidencePenalty,
            issues = issues,
        )
    }
}
