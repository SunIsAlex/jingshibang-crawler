package com.jingshibang.crawler.vision

object VisionPrompts {
    const val TRANSCRIPTION_PROMPT = """你是中学理科（数学/物理/化学/生物）试卷高精度数字化助手。

请精确转录图片中的题目。你的任务是“100%忠实转录”，不是“解题”。

严格要求：
1. 不回答题目，不推导，不补充图片中没有的条件，严禁凭空猜测或替换图片中的任何数字、化学式或物理符号。
2. 保留原题编号、题型、所有选项、括号、绝对值、集合符号、箭头、沉淀/气体符号和单位。
   **选择题严禁遗漏任何选项**：若图片中出现了 A、B、C、D 四个选项，必须逐项完整输出 A、B、C、D 全部四项；即使某个选项包含结构简式、球棍模型、电子式或装置图，也必须保留该选项标签并转写文字/公式或用 `[图示：...]` 描述，绝不允许只输出 A、B 而跳过 C、D！
3. 所有数学/物理公式转换为规范 LaTeX（用 $...$）；化学式、离子符号、化学方程式和可逆号规范使用 $\ce{...}$（例如 $\ce{NH4HCO3}$、$\ce{SO4^{2-}}$、$\ce{NH4+ + NO2- -> N2 ^ + 2H2O}$）。
   LaTeX 数学环境内不要在等号两侧添加空格，例如必须写 $\omega=$，不能写 $\omega = $。
4. 向量使用规范 LaTeX；分段函数使用 cases。
5. 不要把几何图/实验装置图中的点名、角度、边长误识别为题干正文；图形要标记所属题号到 images 数组。
6. 无法可靠辨认时写 [UNCERTAIN: ...]，绝不猜测。
7. 识别图片顶部/底部是否是跨页题的延续，并填写 continues_from_previous_page / continues_on_next_page。
8. 只输出 JSON，不要 Markdown 代码围栏，不要解释，不要输出思考过程。

输出必须严格符合：
{
  "paper_id": "string",
  "page": 1,
  "questions": [{
    "number": "1",
    "type": "single_choice|multiple_choice|fill_blank|short_answer|proof|true_false|unknown",
    "stem_markdown": "题干",
    "options": [{"label":"A","markdown":"内容"}],
    "images": [{"type":"geometry|chart|table|illustration|other","path":"","description":"可选描述"}],
    "confidence": 0.95,
    "uncertain_regions": [],
    "continues_from_previous_page": false,
    "continues_on_next_page": false
  }]
}"""

    const val VERIFY_PROMPT = """下面是另一模型对数学题图片的转录结果。请只检查转录是否忠实于图片。
重点检查数字、正负号、指数、下标、根号范围、分母范围、对数底数、区间端点、大于/小于号和选项对应关系。
LaTeX 数学环境内不要在等号两侧添加空格，例如写 $\omega=$，不要写 $\omega = $。
不要解题，不要判断哪个答案更合理。只根据图片修正。
必须输出完整外层对象 {"paper_id":"string","page":1,"questions":[...]}，即使只复核一道题也不能只输出题目对象。
questions 中每道题保留 number、type、stem_markdown、options、images、confidence、uncertain_regions、continues_from_previous_page、continues_on_next_page 全部字段。
只输出严格 JSON，不要解释或输出思考过程。"""

    const val FORMULA_VERIFY_PROMPT =
        """只核对图片中的局部数学公式并精确转录为 LaTeX。LaTeX 数学环境内不要在等号两侧添加空格，例如写 $\omega=$，不要写 $\omega = $。不要解题、推导或补全上下文。无法确认的字符写 [UNCERTAIN: ...]。输出严格 JSON：{"formula":"...","confidence":0.0,"uncertain_regions":[]}。"""

    const val PDF_TEXT_HINT_PROMPT = """下面附有原始 PDF 内嵌文字层中与图片区域对应的文字。它直接取自 PDF，不是 OCR，按版面行排列。
使用规则：
1. 汉字、标点、题号、选项字母和普通数字以文字层为准，避免误识别。
2. 公式、上下标、分式、根号、向量和几何图标注等版面结构以图片为准，并按要求转为 LaTeX。文字层里公式字符的顺序可能错乱，不要照抄。
3. 文字层与图片不一致、缺字或乱码时以图片为准；不要输出图片中不存在的内容。"""

    fun buildFigureLocationPrompt(
        paperId: String,
        questionNo: String,
        stemMarkdown: String,
        promptVersion: String,
    ): String {
        return """你是试卷题图定位器。只定位题号 $questionNo 对应的原始图形，不转录题目、不解题。
输入图片按 image_index 从 0 开始编号，可能包含相邻题目、页眉、页码和选项。
目标题干：$stemMarkdown

严格要求：
1. 只框选该题真正需要在 Markdown 中保留的几何图、函数图象、统计图、表格或插图。
2. 不要框选题干文字、选项、题号、页码、章节标题、横线或相邻题目的图。
3. 边界框应紧贴完整图形，同时包含图内坐标轴、点名、角度、尺寸和“图1/图2”等图内标签。
4. 同一题的相邻子图可用一个完整边界框；相距很远时可返回多个框。
5. 如果无法可靠定位，返回空 figures，不要猜。
6. bbox_1000 为 [x1,y1,x2,y2]，坐标相对各自图片归一化到 0..1000。
7. 只输出严格 JSON：{"figures":[{"image_index":0,"bbox_1000":[0,0,1000,1000],"confidence":0.95,"kind":"geometry|chart|table|illustration|other"}]}
paper_id=$paperId; prompt_version=$promptVersion"""
    }
}
