package com.jingshibang.crawler

import com.jingshibang.crawler.ai.AiAnswerEntry
import com.jingshibang.crawler.ai.AiPaperFinder
import com.jingshibang.crawler.ai.AiPaperProcessor
import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.config.ThinkingParamMode
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.KnowledgeNode
import com.jingshibang.crawler.model.MistakeDiagnosis
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.model.PdfTextLine
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.pdf.AnswerExtractor
import com.jingshibang.crawler.pdf.EnglishPaperParser
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import com.jingshibang.crawler.vision.VisionExtractOptions
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyEngineTest {

    private fun makePage(pageNo: Int, lines: List<String>, reliable: Boolean = true): PdfPageText {
        val textLines = lines.mapIndexed { idx, text ->
            val top = 220.0 + idx * 36.0
            val item = PdfTextItem(
                text = text,
                left = 80.0,
                right = 80.0 + text.length * 16.0,
                top = top,
                bottom = top + 28.0,
                fontSize = 24.0,
            )
            PdfTextLine(
                text = text,
                items = listOf(item),
                left = item.left,
                top = item.top,
                right = item.right,
                bottom = item.bottom,
                fontSize = item.fontSize,
            )
        }
        return PdfPageText(
            pageNo = pageNo,
            width = 1500,
            height = 2400,
            lines = textLines,
            reliable = reliable,
        )
    }

    @Test
    fun `AnswerExtractor parses interleaved answers and analyses`() {
        val pages = listOf(
            makePage(
                1,
                listOf(
                    "一、选择题",
                    "1. 下列关于电场强度的说法正确的是（  ）",
                    "A. 方向与电荷受力同向  B. 由电场本身决定",
                    "【答案】B",
                    "【解析】电场强度由场源电荷决定，与试探电荷无关。",
                    "因此选 B。",
                    "2. 关于牛顿第一定律下列说法正确的是",
                    "答案：A",
                    "解析：惯性只与质量有关。",
                ),
            ),
        )
        val extracted = AnswerExtractor.extract(pages)
        assertEquals("B", extracted["1"]?.answer)
        assertTrue(extracted["1"]?.analysis?.contains("场源电荷") == true)
        assertTrue(extracted["1"]?.analysis?.contains("因此选 B") == true)
        assertEquals("A", extracted["2"]?.answer)
        assertEquals("惯性只与质量有关。", extracted["2"]?.analysis)
    }

    @Test
    fun `AnswerExtractor parses back-of-paper tables compact ranges numbered words and detailed headings`() {
        val pages = listOf(
            makePage(
                1,
                listOf(
                    "1. 题目一",
                    "2. 题目二",
                ),
            ),
            makePage(
                2,
                listOf(
                    "参考答案",
                    "题号 1 2 3",
                    "答案 A C D",
                    "4-8 ABCDE",
                    "11. to make 12. which/that 13. was built",
                    "19. has served（现在完成时，so far /up to now 标志）",
                    "【21 题详解】",
                    "【答案】B",
                    "【解析】根据文章第二段细节，作者强调环保的重要性。",
                ),
            ),
        )
        val extracted = AnswerExtractor.extract(pages)
        assertEquals("A", extracted["1"]?.answer)
        assertEquals("C", extracted["2"]?.answer)
        assertEquals("D", extracted["3"]?.answer)
        assertEquals("A", extracted["4"]?.answer)
        assertEquals("B", extracted["5"]?.answer)
        assertEquals("E", extracted["8"]?.answer)
        assertEquals("to make", extracted["11"]?.answer)
        assertEquals("which/that", extracted["12"]?.answer)
        assertEquals("was built", extracted["13"]?.answer)
        assertEquals("has served", extracted["19"]?.answer)
        assertEquals("现在完成时，so far /up to now 标志", extracted["19"]?.analysis)
        assertEquals("B", extracted["21"]?.answer)
        assertTrue(extracted["21"]?.analysis?.contains("环保") == true)
    }

    @Test
    fun `EnglishPaperParser extracts Beijing grammar cloze cloze and reading passages with answers`() {
        val pages = listOf(
            makePage(
                1,
                listOf(
                    "第一节 完形填空",
                    "Last summer I decided to take a quiet trip to the mountains with my grandfather so we could watch the stars and talk about our childhood memories together without any distractions.",
                    "1. A. calm B. noisy C. bright D. short",
                    "2. A. ran B. walked C. slept D. jumped",
                    "3. A. hoped B. refused C. forgot D. hid",
                    "4. A. river B. book C. sky D. road",
                    "5. A. proudly B. lazily C. sadly D. barely",
                    "第二节 语法填空",
                    "A",
                    "Yesterday I went to the park 11____ (enjoy) the fresh air and saw a boy 12____ was flying a kite.",
                    "B",
                    "The museum 13____ (build) in 1920 and attracts thousands of visitors every year.",
                    "第二部分 阅读理解",
                    "A",
                    "Urban gardens have transformed abandoned rooftops across Beijing into thriving green spaces that cool nearby buildings, supply fresh vegetables to local communities, and teach children about sustainable living.",
                    "21. According to the passage, what is one benefit of urban gardens?",
                    "A. Cooling nearby buildings B. Increasing traffic C. Raising rent D. Blocking sunlight",
                    "22. What is the best title for this passage?",
                    "A. Old Buildings B. Green Rooftops in the City C. Winter Farming D. City Traffic",
                ),
            ),
            makePage(
                2,
                listOf(
                    "参考答案",
                    "1-5 ABACA",
                    "11. to enjoy 12. who/that 13. was built",
                    "21. A 22. B",
                ),
            ),
        )

        val passages = EnglishPaperParser.parse(pages)
        val grammarPassages = passages.filter { it.sectionType == "grammar_cloze" }
        assertEquals(2, grammarPassages.size)
        val gQuestions = grammarPassages.flatMap { it.questions }
        assertEquals(3, gQuestions.size)
        assertEquals("enjoy", gQuestions[0].blankHint)
        assertEquals("to enjoy", gQuestions[0].answer)
        assertNull(gQuestions[1].blankHint)
        assertEquals("who/that", gQuestions[1].answer)
        assertEquals("build", gQuestions[2].blankHint)
        assertEquals("was built", gQuestions[2].answer)

        val cloze = passages.firstOrNull { it.sectionType == "cloze" }
        assertNotNull(cloze)
        assertEquals(5, cloze!!.questions.size)
        assertEquals("A", cloze.questions[0].answer)
        assertEquals("B", cloze.questions[1].answer)

        val reading = passages.firstOrNull { it.sectionType == "reading" }
        assertNotNull(reading)
        assertEquals(2, reading!!.questions.size)
        assertEquals(SubQuestionType.READING_DETAIL, reading.questions[0].subType)
        assertEquals("A", reading.questions[0].answer)
        assertEquals(SubQuestionType.READING_MAIN, reading.questions[1].subType)
        assertEquals("B", reading.questions[1].answer)
    }

    @Test
    fun `AnswerGrader grades single multiple true-false and multi-variant fill-blank answers`() {
        assertTrue(AnswerGrader.grade(QuestionType.SINGLE_CHOICE, "B", "b").isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.SINGLE_CHOICE, "B", "C").isCorrect)

        assertTrue(AnswerGrader.grade(QuestionType.MULTIPLE_CHOICE, "ACD", "d c a").isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.MULTIPLE_CHOICE, "ACD", "AC").isCorrect)

        assertTrue(AnswerGrader.grade(QuestionType.TRUE_FALSE, "正确", "T").isCorrect)
        assertTrue(AnswerGrader.grade(QuestionType.TRUE_FALSE, "×", "false").isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.TRUE_FALSE, "对", "错").isCorrect)

        assertTrue(AnswerGrader.grade(QuestionType.FILL_BLANK, "which / that", "That.").isCorrect)
        assertTrue(AnswerGrader.grade(QuestionType.FILL_BLANK, "to make 或 making", "  to   make ").isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.FILL_BLANK, "which / that", "where").isCorrect)

        // Parenthetical Chinese commentary inside original paper answer
        val parenFill = AnswerGrader.grade(
            QuestionType.FILL_BLANK,
            "has served（现在完成时，so far /up to now 标志）",
            "has served",
        )
        assertTrue(parenFill.isCorrect)
        assertEquals("has served", parenFill.normalizedExpected)

        val parenMultiVariant = AnswerGrader.grade(
            QuestionType.FILL_BLANK,
            "who/that（定语从句，先行词 anyone，关系词用 who）",
            "who",
        )
        assertTrue(parenMultiVariant.isCorrect)
        assertTrue(
            AnswerGrader.grade(
                QuestionType.FILL_BLANK,
                "who/that（定语从句，先行词 anyone，关系词用 who）",
                "that",
            ).isCorrect,
        )

        val parenChoice = AnswerGrader.grade(
            QuestionType.SINGLE_CHOICE,
            "B（排除A、C项）",
            "B",
        )
        assertTrue(parenChoice.isCorrect)
        assertEquals("B", parenChoice.normalizedExpected)

        val noAns = AnswerGrader.grade(QuestionType.SINGLE_CHOICE, null, "A")
        assertFalse(noAns.isCorrect)
        assertTrue(noAns.message.contains("暂无标准答案"))
    }

    @Test
    fun `BeijingSyllabus infers commute-friendly vs heavy scratchpad levels and syllabus nodes`() {
        val engGrammar = BeijingSyllabus.inferQuestionMeta(
            subject = "英语",
            paperTitle = "2026年北京海淀高三一模英语试卷",
            questionType = QuestionType.FILL_BLANK,
            stemMarkdown = "第 11 空（提示词：enjoy）：Yesterday I went to the park 11____ (enjoy) the fresh air.",
            optionsCount = 0,
            hasImages = false,
            explicitSubType = SubQuestionType.GRAMMAR_CLOZE,
        )
        assertEquals(ScratchpadLevel.NONE, engGrammar.scratchpadLevel)
        assertEquals("mock1", engGrammar.sourceTier)
        assertTrue(engGrammar.estimatedSec <= 90)

        val chemConcept = BeijingSyllabus.inferQuestionMeta(
            subject = "化学",
            paperTitle = "2025年北京高考真题化学试卷",
            questionType = QuestionType.SINGLE_CHOICE,
            stemMarkdown = "下列关于原电池正极和负极反应的说法正确的是（  ）",
            optionsCount = 4,
            hasImages = false,
        )
        assertEquals(ScratchpadLevel.NONE, chemConcept.scratchpadLevel)
        assertTrue("CHEM_ELECTRO" in chemConcept.nodeCodes)

        val phyEssay = BeijingSyllabus.inferQuestionMeta(
            subject = "物理",
            paperTitle = "2025年北京西城高三二模物理试卷",
            questionType = QuestionType.SHORT_ANSWER,
            stemMarkdown = "（18分）如图所示，质量为m的导体棒在匀强磁场中由静止释放，求：(1) 最大速度；(2) 焦耳热。",
            optionsCount = 0,
            hasImages = true,
        )
        assertEquals(ScratchpadLevel.HEAVY, phyEssay.scratchpadLevel)
        assertEquals(SubQuestionType.PHY_CALC_ESSAY, phyEssay.subType)
        assertTrue(phyEssay.difficultyLevel >= 4)
        assertTrue(phyEssay.estimatedSec >= 180)
        assertTrue("PHY_EM_INDUCTION" in phyEssay.nodeCodes || "PHY_MAGNETIC" in phyEssay.nodeCodes)

        val bioGenetics = BeijingSyllabus.inferQuestionMeta(
            subject = "生物",
            paperTitle = "2026年北京朝阳高三期末生物",
            questionType = QuestionType.SINGLE_CHOICE,
            stemMarkdown = "根据某家族遗传系谱图，求 F2 代中杂合子的基因型比例",
            optionsCount = 4,
            hasImages = true,
        )
        assertEquals(ScratchpadLevel.HEAVY, bioGenetics.scratchpadLevel)
        assertEquals(SubQuestionType.BIO_GENETICS, bioGenetics.subType)
        assertTrue("BIO_GENETICS" in bioGenetics.nodeCodes)

        val engReading = BeijingSyllabus.inferQuestionMeta(
            subject = "英语",
            paperTitle = "2026北京十五中高三12月月考英语",
            questionType = QuestionType.SINGLE_CHOICE,
            stemMarkdown = "What is the best title for this passage?",
            optionsCount = 4,
            hasImages = false,
            explicitSubType = SubQuestionType.READING_MAIN,
        )
        assertEquals(listOf("ENG_READ_MAIN"), engReading.nodeCodes)
        assertFalse("ENG_GRAM_CLAUSE" in engReading.nodeCodes)
    }

    @Test
    fun `MistakeDiagnosis serializes and deserializes round-trip`() {
        val original = MistakeDiagnosis(
            rootCauseCategory = "grammar_confusion",
            rootCauseLabel = "非谓语主被动混淆",
            specificFlaw = "把过去分词作定语误判为主动形式",
            confusedPair = "doing vs done",
            microSkills = listOf("找逻辑主语", "判断主被动关系"),
            recommendedNodeCodes = listOf("ENG_GRAM_NONFINITE"),
            targetSubTypes = listOf("grammar_cloze"),
            targetDiffMin = 2,
            targetDiffMax = 4,
            searchKeywords = listOf("北京 高三 英语 语法填空"),
            coachingTip = "先画出被修饰名词，再问它和动词是主动还是被动。",
        )
        val json = original.toJson()
        val parsed = MistakeDiagnosis.fromJson(json)
        assertNotNull(parsed)
        assertEquals(original, parsed)
    }

    @Test
    fun `CrawlerConfig defaults to DeepSeek vision and reuses DeepSeek key`() {
        val defaultCfg = CrawlerConfig(aiApiKey = "sk-ds-test-key")
        assertTrue(defaultCfg.visionUseDeepSeek)
        assertEquals("https://api.deepseek.com/v1", defaultCfg.effectiveVisionApiUrl)
        assertEquals("sk-ds-test-key", defaultCfg.effectiveVisionApiKey)
        assertEquals("deepseek-flash", defaultCfg.effectiveVisionModel)
        assertTrue(defaultCfg.isVisionConfigured)

        val customCfg = defaultCfg.copy(
            visionUseDeepSeek = false,
            apiUrl = "https://custom.vision/v1",
            apiKey = "sk-custom-v",
            visionModel = "Qwen/Qwen3-VL-32B-Instruct",
        )
        assertEquals("https://custom.vision/v1", customCfg.effectiveVisionApiUrl)
        assertEquals("sk-custom-v", customCfg.effectiveVisionApiKey)
        assertEquals("Qwen/Qwen3-VL-32B-Instruct", customCfg.effectiveVisionModel)
        assertTrue(customCfg.isVisionConfigured)
    }

    @Test
    fun `OpenAiVisionProvider calls DeepSeek multimodal endpoint cleanly and tolerates null reasoning_content`() = runTest {
        val server = MockWebServer()
        val visionResultJson = """{"paper_id":"p-1","page":1,"questions":[{"number":"1","type":"fill_blank","stem_markdown":"计算 1+1=____","options":[],"images":[],"confidence":0.99,"uncertain_regions":[],"continues_from_previous_page":false,"continues_on_next_page":false}]}"""
        val mockResponseBody = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", visionResultJson)
                        .put("reasoning_content", JSONObject.NULL),
                ),
            ),
        ).toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(mockResponseBody))
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val cfg = CrawlerConfig(
                visionUseDeepSeek = true,
                aiApiUrl = baseUrl,
                aiApiKey = "sk-deepseek-vision-secret",
                visionModel = "deepseek-flash",
                visionDisableThinking = true,
                visionThinkingParamMode = ThinkingParamMode.AUTO,
            )
            val provider = OpenAiVisionProvider(cfg)
            val qs = provider.extractQuestion(
                images = listOf(byteArrayOf(1, 2, 3, 4)),
                options = VisionExtractOptions(paperId = "p-1", page = 1, promptVersion = "v1"),
            )
            assertEquals(1, qs.size)
            assertEquals("1", qs[0].number)

            val recorded = server.takeRequest()
            assertEquals("Bearer sk-deepseek-vision-secret", recorded.getHeader("Authorization"))
            val reqJson = JSONObject(recorded.body.readUtf8())
            assertEquals("deepseek-flash", reqJson.getString("model"))
            assertFalse("DeepSeek must not receive Qwen enable_thinking", reqJson.has("enable_thinking"))
            assertEquals("disabled", reqJson.getJSONObject("thinking").getString("type"))
            val contentArr = reqJson.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            assertEquals("image_url", contentArr.getJSONObject(1).getString("type"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `AiPaperProcessor separates answers from explanations and extracts spotless passages and questions`() = runTest {
        val server = MockWebServer()
        val answerResponseJson = """
            {"answers":[
              {"number":"19","answer":"has served（现在完成时，so far /up to now 标志）","analysis":"up to now 是现在完成时标志"},
              {"number":"34","answer":"B","analysis":"全文围绕 AI 展开"}
            ]}
        """.trimIndent()
        val examResponseJson = """
            {
              "passages": [
                {"ref_id":"p1","section_type":"grammar_cloze","label":"语法填空 C","title":null,"passage_text":"Up to now, this classic pattern ____19____ (serve) readers well for centuries."}
              ],
              "questions": [
                {
                  "number":"19",
                  "passage_ref":"p1",
                  "type":"fill_blank",
                  "sub_type":"grammar_cloze",
                  "stem_markdown":"Up to now, this classic pattern ____19____ (serve) readers well for centuries.",
                  "blank_hint":"serve",
                  "options":[],
                  "answer":null,
                  "analysis":null,
                  "difficulty_level":2,
                  "scratchpad_level":0,
                  "estimated_sec":40,
                  "node_codes":["ENG_GRAM_TENSE"]
                },
                {
                  "number":"34",
                  "passage_ref":null,
                  "type":"single_choice",
                  "sub_type":"reading_main",
                  "stem_markdown":"Which would be the best title for the passage?",
                  "blank_hint":null,
                  "options":[
                    {"label":"A","markdown":"Will Science Lead Evolution?"},
                    {"label":"B","markdown":"Could AI Save Us?"},
                    {"label":"C","markdown":"Are Space Adventurers Pioneers?"},
                    {"label":"D","markdown":"Is Complex Intelligence Coming?"}
                  ],
                  "answer":null,
                  "analysis":null,
                  "difficulty_level":3,
                  "scratchpad_level":0,
                  "estimated_sec":75,
                  "node_codes":["ENG_READ_MAIN"]
                }
              ]
            }
        """.trimIndent()

        fun wrapChat(content: String): String = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)),
            ),
        ).toString()

        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapChat(answerResponseJson)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapChat(examResponseJson)))
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val cfg = CrawlerConfig(aiApiUrl = baseUrl, aiApiKey = "sk-ds-test", aiModel = "deepseek-flash")
            val pages = listOf(
                makePage(
                    1,
                    listOf(
                        "第二节 语法填空",
                        "Up to now, this classic pattern ____19____ (serve) readers well for centuries.",
                        "第二部分 阅读理解",
                        "34. Which would be the best title for the passage?",
                        "D. Is Complex Intelligence Coming? 第二节:根据短文内容,从短文后的选项中选出...",
                    ),
                ),
                makePage(
                    2,
                    listOf(
                        "参考答案",
                        "19. has served（现在完成时，so far /up to now 标志）",
                        "34. B",
                    ),
                ),
            )
            val nodes = BeijingSyllabus.nodesForSubject("英语").mapIndexed { idx, s ->
                KnowledgeNode(idx.toLong() + 1, s.code, s.subject, s.parentCode, s.name, s.examWeight)
            }
            val processed = AiPaperProcessor(cfg).processPages("2026北京十五中高三12月月考英语", "英语", pages, nodes)
            assertEquals(1, processed.passages.size)
            assertEquals(2, processed.questions.size)
            assertEquals(2, processed.aiRequests)

            val q19 = processed.questions[0]
            assertEquals("has served", q19.answer)
            assertTrue(q19.analysis?.contains("现在完成时") == true)
            assertEquals("serve", q19.blankHint)
            assertEquals(AnswerSource.PAPER, q19.answerSource)
            assertEquals(listOf("ENG_GRAM_TENSE"), q19.nodeCodes)
            assertNotNull(q19.passageRef)

            val q34 = processed.questions[1]
            assertEquals("B", q34.answer)
            assertEquals("Is Complex Intelligence Coming?", q34.options.last().markdown)
            assertEquals(listOf("ENG_READ_MAIN"), q34.nodeCodes)

            // Verify thinking disabled on DeepSeek requests
            val req1 = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("disabled", req1.getJSONObject("thinking").getString("type"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `AiPaperFinder relaxes zero-hit keyword automatically and selects best fresh Beijing paper`() = runTest {
        val server = MockWebServer()
        val planJson = """
            {"queries":[
              {"label":"专题词：化学平衡","keyword":"化学平衡","subject":"化学","grade":"","region":""},
              {"label":"海淀高三化学兜底","keyword":"","subject":"化学","grade":"高三","region":"海淀"}
            ]}
        """.trimIndent()
        val pickJson = """
            {"selected_ids":["200002"],"reason":"海淀高三一模化学涵盖完整化学平衡与水溶液高频考点"}
        """.trimIndent()
        fun wrapChat(content: String): String = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)),
            ),
        ).toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapChat(planJson)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapChat(pickJson)))
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val cfg = CrawlerConfig(aiApiUrl = baseUrl, aiApiKey = "sk-ds-test", aiModel = "deepseek-flash")
            val finder = AiPaperFinder(cfg)
            val result = finder.findBestPapers(
                subject = "化学",
                goalDescription = "反应速率·化学平衡与水溶液",
                sceneMode = StudySceneMode.COMMUTE,
                existingPaperIds = setOf("200001"),
                maxPick = 1,
                searchExecutor = { opts ->
                    if (opts.keyword == "化学平衡") {
                        emptyList() // Simulate 0 hits on narrow query!
                    } else {
                        listOf(
                            PaperListItem(id = "200001", storeName = "已采集旧卷", storeSubject = "化学", storeGrade = "高三", district = "海淀"),
                            PaperListItem(id = "200002", storeName = "2026北京海淀高三一模化学", storeSubject = "化学", storeGrade = "高三", district = "海淀"),
                            PaperListItem(id = "200003", storeName = "2024北京普通月考化学", storeSubject = "化学", storeGrade = "高三", district = "北京"),
                        )
                    }
                },
            )
            assertEquals(1, result.selectedPapers.size)
            assertEquals("200002", result.selectedPapers[0].id)
            assertEquals("200002", result.allCandidates[0].id)
            assertTrue(result.executedQueries.size >= 2)
            assertTrue(result.reason.contains("化学平衡"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `AiPaperProcessor drops spurious blank_hint on Chemistry and infers hasImage for apparatus questions`() = runTest {
        val server = MockWebServer()
        val chemJson = """
            {
              "passages": [],
              "questions": [
                {
                  "number":"1",
                  "passage_ref":null,
                  "source_page":1,
                  "has_image":false,
                  "type":"single_choice",
                  "sub_type":"chem_experiment",
                  "stem_markdown":"下列实验的对应操作中，不合理的是（  ）",
                  "blank_hint":"leave",
                  "options":[
                    {"label":"A","markdown":"用 NaOH 标准溶液滴定 HCl 溶液"},
                    {"label":"B","markdown":"稀释浓硫酸"}
                  ],
                  "answer":"B",
                  "analysis":"稀释浓硫酸应将浓硫酸沿杯壁缓慢注入水中",
                  "difficulty_level":2,
                  "scratchpad_level":0,
                  "estimated_sec":50,
                  "node_codes":["CHEM_EXPERIMENT"]
                }
              ]
            }
        """.trimIndent()
        val wrapped = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put("message", JSONObject().put("role", "assistant").put("content", chemJson)),
            ),
        ).toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapped))
        server.start()
        try {
            val cfg = CrawlerConfig(aiApiUrl = server.url("/v1").toString().trimEnd('/'), aiApiKey = "sk-test", aiModel = "deepseek-flash")
            val pages = listOf(makePage(1, listOf("1. 下列实验的对应操作中，不合理的是（ ）")))
            val nodes = BeijingSyllabus.nodesForSubject("化学").mapIndexed { idx, s ->
                KnowledgeNode(idx.toLong() + 1, s.code, s.subject, s.parentCode, s.name, s.examWeight)
            }
            val processed = AiPaperProcessor(cfg).processPages("2017-2026北京高考真题化学汇编", "化学", pages, nodes)
            assertEquals(1, processed.questions.size)
            val q = processed.questions[0]
            assertNull("Chemistry choice question must never keep blank_hint", q.blankHint)
            assertTrue("Experimental apparatus question should infer hasImage=true", q.hasImage)
            assertEquals(1, q.sourcePage)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `cleanVisionQuestions drops mismatched candidate analysis and preserves verified answer`() = runTest {
        val server = MockWebServer()
        val respJson = """
            {
              "questions": [
                {
                  "number":"2",
                  "type":"single_choice",
                  "sub_type":"chem_concept",
                  "stem_markdown":"下列反应中，体现 $\\ce{SO2}$ 还原性的是（ ）",
                  "blank_hint":null,
                  "has_image":false,
                  "options":[{"label":"A","markdown":"$\\ce{H2SO3}$ 加热分解"}],
                  "answer":null,
                  "analysis":null,
                  "difficulty_level":2,
                  "scratchpad_level":0,
                  "estimated_sec":50,
                  "node_codes":["CHEM_REDOX_ION"]
                }
              ]
            }
        """.trimIndent()
        val wrapped = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put("message", JSONObject().put("role", "assistant").put("content", respJson)),
            ),
        ).toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapped))
        server.start()
        try {
            val cfg = CrawlerConfig(aiApiUrl = server.url("/v1").toString().trimEnd('/'), aiApiKey = "sk-test", aiModel = "deepseek-flash")
            val rawQ = ExtractedQuestion(
                number = "2",
                type = QuestionType.SINGLE_CHOICE,
                stemMarkdown = "下列反应中，体现 $\\ce{SO2}$ 还原性的是（ ）",
                options = listOf(ExtractedOption("A", "$\\ce{H2SO3}$ 加热分解")),
                confidence = 0.95,
            )
            val nodes = BeijingSyllabus.nodesForSubject("化学").mapIndexed { idx, s ->
                KnowledgeNode(idx.toLong() + 1, s.code, s.subject, s.parentCode, s.name, s.examWeight)
            }
            val cleaned = AiPaperProcessor(cfg).cleanVisionQuestions(
                paperTitle = "化学测试卷",
                subject = "化学",
                questions = listOf(rawQ),
                syllabusNodes = nodes,
                candidateAnswers = mapOf("2" to AiAnswerEntry("B", "A项碳酸氢铵分解生成氨气，氮元素化合价保持-3")),
            )
            val q2 = cleaned["2"]
            assertNotNull(q2)
            assertNull("Mismatched answer must stay null", q2!!.answer)
            assertNull("Mismatched analysis must stay null", q2.analysis)
            assertEquals(AnswerSource.NONE, q2.answerSource)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `AnswerGrader detects and grades multi-choice questions including embedded sub-questions`() {
        // 1. Standard multi-choice tagged as SINGLE_CHOICE by mistake
        assertTrue(AnswerGrader.isMultipleChoice(QuestionType.SINGLE_CHOICE, "下列说法正确的是", "AC", hasOptions = true))
        assertTrue(AnswerGrader.grade(QuestionType.SINGLE_CHOICE, "AC", "CA", hasOptions = true).isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.SINGLE_CHOICE, "AC", "A", hasOptions = true).isCorrect)

        // 2. Multi-part short_answer with embedded multi-choice sub-question (like Q#19 "(7) ABC")
        val q19Ans = "（1）\$\\ce{O2}\$；（2）说明含有\$\\ce{Cu(I)}\$；（7）ABC"
        assertTrue(AnswerGrader.isMultipleChoice(QuestionType.SHORT_ANSWER, "实验小组发现...", q19Ans, hasOptions = true))
        assertEquals("ABC", AnswerGrader.extractChoiceAnswer(QuestionType.SHORT_ANSWER, q19Ans, hasOptions = true))
        assertTrue(AnswerGrader.grade(QuestionType.SHORT_ANSWER, q19Ans, "ABC", hasOptions = true).isCorrect)
        assertFalse(AnswerGrader.grade(QuestionType.SHORT_ANSWER, q19Ans, "AB", hasOptions = true).isCorrect)

        // 3. Multi-part fill_blank with embedded multi-choice sub-question (like Q#15 "(2) CD")
        val q15Ans = "（1）第三周期第ⅣA族；（2）CD；（3）[Ar]3d10"
        assertTrue(AnswerGrader.isMultipleChoice(QuestionType.FILL_BLANK, "金属有机框架材料", q15Ans, hasOptions = true))
        assertEquals("CD", AnswerGrader.extractChoiceAnswer(QuestionType.FILL_BLANK, q15Ans, hasOptions = true))
        assertTrue(AnswerGrader.grade(QuestionType.FILL_BLANK, q15Ans, "CD", hasOptions = true).isCorrect)

        // 4. Stem cue triggers multi-select even without answer
        assertTrue(AnswerGrader.isMultipleChoice(QuestionType.SINGLE_CHOICE, "下列说法正确的是（多选，填字母）", null, hasOptions = true))

        // 5. Ordinary single-choice stays single-select
        assertFalse(AnswerGrader.isMultipleChoice(QuestionType.SINGLE_CHOICE, "下列说法正确的是", "B", hasOptions = true))
    }
}
