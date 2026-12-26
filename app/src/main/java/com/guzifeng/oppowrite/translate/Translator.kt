package com.guzifeng.oppowrite.translate

import android.content.Context
import com.guzifeng.oppowrite.data.IndexDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class TranslateMode(val label: String) { LOCAL("本地词典"), API("API 大模型") }

interface TranslatorEngine {
    val name: String
    suspend fun translate(text: String): String
}

/** 接口配置统一存 SharedPreferences（主 agent 已实现，子 agent 勿改本文件上半部分签名）。 */
object ApiSettings {
    private const val SP = "translator_api_cfg"
    fun getBaseUrl(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
    fun setBaseUrl(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("base_url", v).apply() }
    fun getApiKey(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("api_key", "") ?: ""
    fun setApiKey(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("api_key", v).apply() }
    fun getModel(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
    fun setModel(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("model", v).apply() }
    fun getMode(context: Context): TranslateMode = TranslateMode.valueOf(context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("mode", TranslateMode.LOCAL.name) ?: TranslateMode.LOCAL.name)
    fun setMode(context: Context, v: TranslateMode) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("mode", v.name).apply() }
}

/**
 * 纯 Kotlin 离线学术词典引擎（不依赖 Android Context，可直接在 JVM 单测中断言）。
 * 短语/连字符术语优先于单词匹配；支持简单词形还原；未收录词保留英文原词。
 */
object LocalLexiconEngine {

    //region 短语（多词 / 连字符），最长优先匹配
    private val phrases: Map<String, String> = mapOf(
        "self-attention mechanism" to "自注意力机制",
        "multi-head attention" to "多头注意力",
        "multi-head attention mechanism" to "多头注意力机制",
        "machine learning" to "机器学习",
        "deep learning" to "深度学习",
        "neural network" to "神经网络",
        "neural networks" to "神经网络",
        "deep neural network" to "深度神经网络",
        "deep neural networks" to "深度神经网络",
        "convolutional neural network" to "卷积神经网络",
        "recurrent neural network" to "循环神经网络",
        "gradient descent" to "梯度下降",
        "state-of-the-art" to "最先进的",
        "state of the art" to "最先进的",
        "fine-tuning" to "微调",
        "parallel processing" to "并行计算",
        "sequence transduction" to "序列转换",
        "sequence-to-sequence" to "序列到序列",
        "positional encoding" to "位置编码",
        "natural language processing" to "自然语言处理",
        "computer vision" to "计算机视觉",
        "attention mechanism" to "注意力机制",
        "attention weight" to "注意力权重",
        "attention weights" to "注意力权重",
        "feed-forward network" to "前馈网络",
        "transformer architecture" to "Transformer 架构",
        "transformer model" to "Transformer 模型",
        "language model" to "语言模型",
        "language models" to "语言模型",
        "word embedding" to "词嵌入",
        "word embeddings" to "词嵌入",
        "training dataset" to "训练数据集",
        "test dataset" to "测试数据集",
        "benchmark dataset" to "基准数据集",
        "training data" to "训练数据",
        "test data" to "测试数据",
        "training set" to "训练集",
        "validation set" to "验证集",
        "test set" to "测试集",
        "loss function" to "损失函数",
        "evaluation metric" to "评估指标",
        "training process" to "训练过程",
        "inference time" to "推理时间",
        "computational efficiency" to "计算效率",
        "translation quality" to "翻译质量",
        "speech recognition" to "语音识别",
        "image classification" to "图像分类",
        "image generation" to "图像生成",
        "object detection" to "目标检测",
        "reinforcement learning" to "强化学习",
        "transfer learning" to "迁移学习",
        "supervised learning" to "监督学习",
        "unsupervised learning" to "无监督学习",
        "representation learning" to "表示学习",
        "hidden state" to "隐藏状态",
        "hidden states" to "隐藏状态",
        "output sequence" to "输出序列",
        "output sequences" to "输出序列",
        "input sequence" to "输入序列",
        "large language model" to "大语言模型",
        "large language models" to "大语言模型",
        "pre-trained model" to "预训练模型",
        "neural machine translation" to "神经机器翻译",
        "word segmentation" to "分词",
        "feature extraction" to "特征提取",
        "feature map" to "特征图",
        "batch normalization" to "批归一化",
        "residual connection" to "残差连接",
        "recurrent network" to "循环网络",
        "sequence model" to "序列模型",
        "attention head" to "注意力头",
        "key-value pair" to "键值对",
        "output token" to "输出令牌",
        "input token" to "输入令牌",
        "end-to-end" to "端到端",
        "ablation study" to "消融实验",
        "baseline model" to "基线模型",
        "learning rate" to "学习率",
        "random forest" to "随机森林",
        "support vector machine" to "支持向量机",
        "principal component analysis" to "主成分分析",
        "cross validation" to "交叉验证",
        "ground truth" to "真实标签",
        "mutual information" to "互信息",
        "information retrieval" to "信息检索",
        "collaborative filtering" to "协同过滤",
        "content-based filtering" to "基于内容的过滤",
        "reward signal" to "奖励信号",
        "value function" to "价值函数",
        "real world" to "真实世界",
        "self attention" to "自注意力",
        "optical character recognition" to "光学字符识别",
        "data augmentation" to "数据增强",
        "regularization term" to "正则项",
        "gradient based" to "基于梯度的",
        "computational graph" to "计算图",
        "training objective" to "训练目标",
        "empirical study" to "实证研究",
        "experimental results" to "实验结果",
        "qualitative analysis" to "定性分析",
        "quantitative analysis" to "定量分析"
    )
    //endregion

    //region 单词 / 虚词
    private val words: Map<String, String> = mapOf(
        // 常见虚词
        "the" to "这", "is" to "是", "are" to "是", "was" to "是", "were" to "是",
        "be" to "是", "been" to "是", "being" to "存在", "of" to "的", "in" to "在…中",
        "for" to "用于", "to" to "到", "and" to "和", "with" to "与", "on" to "在…上",
        "a" to "一个", "an" to "一个", "we" to "我们", "our" to "我们的", "that" to "该",
        "which" to "该", "this" to "这", "by" to "通过", "from" to "从", "as" to "作为",
        "can" to "能够", "it" to "它", "its" to "它的", "these" to "这些", "those" to "那些",
        "they" to "他们", "their" to "他们的", "them" to "他们", "us" to "我们", "you" to "你",
        "your" to "你的", "he" to "他", "she" to "她", "his" to "他的", "her" to "她的",
        "will" to "将", "would" to "将", "should" to "应该", "may" to "可能", "might" to "可能",
        "must" to "必须", "could" to "可以", "have" to "具有", "has" to "具有", "had" to "具有",
        "do" to "做", "does" to "做", "did" to "做", "not" to "不", "no" to "不", "but" to "但是",
        "or" to "或者", "if" to "如果", "then" to "然后", "than" to "比", "such" to "这样的",
        "also" to "此外", "however" to "然而", "thus" to "因此", "therefore" to "因此",
        "based" to "基于", "upon" to "在…上", "between" to "之间", "among" to "之中",
        "within" to "内", "without" to "没有", "via" to "通过", "per" to "每", "each" to "每个",
        "all" to "所有", "any" to "任何", "both" to "两者", "more" to "更多", "most" to "最",
        "other" to "其他", "others" to "其他", "some" to "一些", "when" to "当…时",
        "where" to "其中", "while" to "而", "after" to "之后", "before" to "之前",
        "during" to "在…期间", "through" to "通过", "into" to "进入", "onto" to "到…上",
        "over" to "超过", "under" to "之下", "again" to "再次", "further" to "进一步",
        "once" to "一次", "here" to "这里", "there" to "那里", "only" to "仅", "just" to "仅",
        "very" to "非常", "many" to "许多", "much" to "大量", "few" to "少数", "first" to "第一",
        "second" to "第二", "last" to "最后", "next" to "下一个", "previous" to "先前的",
        "following" to "以下", "above" to "上述", "below" to "以下", "respectively" to "分别",
        "corresponding" to "相应的", "relevant" to "相关的", "different" to "不同的",
        "similar" to "相似的", "same" to "相同的", "general" to "一般", "specific" to "特定的",
        "main" to "主要", "major" to "主要", "high" to "高", "low" to "低", "large" to "大",
        "small" to "小", "long" to "长", "short" to "短", "new" to "新", "old" to "旧",
        "recent" to "最近的", "current" to "当前的", "proposed" to "提出的", "existing" to "现有",
        "known" to "已知", "given" to "给定", "using" to "使用", "use" to "使用", "used" to "使用",
        "show" to "表明", "shows" to "表明", "shown" to "显示", "present" to "提出",
        "presents" to "提出", "presented" to "提出",
        // 论文与方法
        "paper" to "论文", "study" to "研究", "approach" to "方法", "approaches" to "方法",
        "method" to "方法", "methods" to "方法", "result" to "结果", "results" to "结果",
        "system" to "系统", "problem" to "问题", "data" to "数据", "model" to "模型",
        "models" to "模型", "task" to "任务", "tasks" to "任务", "performance" to "性能",
        "experiment" to "实验", "experiments" to "实验", "evaluation" to "评估",
        "evaluate" to "评估", "evaluated" to "评估", "compare" to "比较", "comparison" to "比较",
        "baseline" to "基线", "ablation" to "消融", "hyperparameter" to "超参数",
        "hyperparameters" to "超参数", "parameter" to "参数", "parameters" to "参数",
        "weight" to "权重", "weights" to "权重", "bias" to "偏置", "activation" to "激活",
        "relu" to "ReLU", "sigmoid" to "Sigmoid", "softmax" to "Softmax", "dropout" to "Dropout",
        "batch" to "批次", "epoch" to "轮次", "epochs" to "轮次", "optimizer" to "优化器",
        "momentum" to "动量", "scheduler" to "调度器", "regularization" to "正则化",
        "overfitting" to "过拟合", "underfitting" to "欠拟合", "generalization" to "泛化",
        "generalize" to "泛化", "robust" to "鲁棒的", "robustness" to "鲁棒性",
        "noise" to "噪声", "noisy" to "含噪的", "signal" to "信号", "signals" to "信号",
        "pixel" to "像素", "pixels" to "像素", "vector" to "向量", "matrix" to "矩阵",
        "tensor" to "张量", "tensors" to "张量", "dimension" to "维度", "dimensions" to "维度",
        "projection" to "投影", "similarity" to "相似度", "distance" to "距离", "cosine" to "余弦",
        "euclidean" to "欧氏", "clustering" to "聚类", "cluster" to "簇", "classification" to "分类",
        "classifier" to "分类器", "regression" to "回归", "detection" to "检测",
        "recognition" to "识别", "segmentation" to "分割", "localization" to "定位",
        "embedding" to "嵌入", "head" to "头", "query" to "查询", "queries" to "查询",
        "key" to "键", "keys" to "键", "value" to "值", "values" to "值", "context" to "上下文",
        "window" to "窗口", "windows" to "窗口", "token" to "令牌", "tokens" to "令牌",
        "vocabulary" to "词表", "vocab" to "词表", "corpus" to "语料库", "synonym" to "同义词",
        "semantics" to "语义", "semantic" to "语义", "syntactic" to "句法的", "grammar" to "语法",
        "phrase" to "短语", "phrases" to "短语", "sentence" to "句子", "sentences" to "句子",
        "paragraph" to "段落", "document" to "文档", "documents" to "文档", "text" to "文本",
        "textual" to "文本的", "knowledge" to "知识", "reasoning" to "推理", "intelligence" to "智能",
        "intelligent" to "智能的", "agent" to "智能体", "agents" to "智能体", "environment" to "环境",
        "reward" to "奖励", "policy" to "策略", "exploration" to "探索", "exploitation" to "利用",
        "strategy" to "策略", "strategies" to "策略", "planning" to "规划", "plan" to "计划",
        "simulation" to "仿真", "simulator" to "模拟器", "synthetic" to "合成的",
        "metrics" to "指标", "metric" to "指标", "accuracy" to "准确率", "precision" to "精确率",
        "recall" to "召回率", "score" to "得分", "scores" to "得分", "statistics" to "统计",
        "statistical" to "统计的", "probability" to "概率", "distribution" to "分布",
        "random" to "随机", "stochastic" to "随机的", "deterministic" to "确定性的",
        "expectation" to "期望", "variance" to "方差", "mean" to "均值", "average" to "平均",
        "prior" to "先验", "posterior" to "后验", "likelihood" to "似然", "bayesian" to "贝叶斯的",
        "entropy" to "熵", "information" to "信息", "index" to "索引", "indexing" to "索引",
        "search" to "搜索", "ranking" to "排序", "rank" to "排名", "relevance" to "相关性",
        "recommend" to "推荐", "recommendation" to "推荐", "personalized" to "个性化的",
        "filter" to "过滤", "filtering" to "过滤",
        // 机器学习核心词
        "transformer" to "Transformer", "attention" to "注意力", "neural" to "神经的",
        "network" to "网络", "networks" to "网络", "gradient" to "梯度", "descent" to "下降",
        "convolution" to "卷积", "convolutional" to "卷积的", "encoder" to "编码器",
        "decoder" to "解码器", "inference" to "推理", "training" to "训练", "benchmark" to "基准",
        "dataset" to "数据集", "datasets" to "数据集", "layer" to "层", "layers" to "层",
        "optimization" to "优化", "representation" to "表示", "representations" to "表示",
        "feature" to "特征", "features" to "特征", "sequence" to "序列", "sequences" to "序列",
        "pretraining" to "预训练", "alignment" to "对齐", "reinforcement" to "强化",
        "diffusion" to "扩散", "retrieval" to "检索", "augmented" to "增强的",
        "augmentation" to "增强", "latency" to "延迟", "throughput" to "吞吐量",
        "architecture" to "架构", "architectures" to "架构", "learning" to "学习",
        "deep" to "深度的", "recurrent" to "循环的", "hidden" to "隐藏的", "output" to "输出",
        "input" to "输入", "encoded" to "编码的", "decoded" to "解码的", "objective" to "目标",
        "loss" to "损失", "function" to "函数", "functions" to "函数", "state" to "状态",
        "states" to "状态", "art" to "技术", "research" to "研究", "survey" to "综述",
        "introduction" to "引言", "background" to "背景", "related" to "相关", "work" to "工作",
        "methodology" to "方法", "conclusion" to "结论", "references" to "参考文献",
        "abstract" to "摘要", "figure" to "图", "table" to "表", "section" to "节",
        "chapter" to "章", "appendix" to "附录", "equation" to "公式", "equations" to "公式",
        "theorem" to "定理", "proof" to "证明", "definition" to "定义", "example" to "示例",
        "examples" to "示例", "note" to "注", "notes" to "注", "caption" to "题注",
        "word" to "词", "words" to "词", "letter" to "字母", "character" to "字符",
        "characters" to "字符", "symbol" to "符号", "symbols" to "符号", "number" to "数字",
        "numbers" to "数字", "count" to "计数", "set" to "集合", "sets" to "集合",
        "graph" to "图", "graphs" to "图", "node" to "节点", "nodes" to "节点", "edge" to "边",
        "edges" to "边", "path" to "路径", "paths" to "路径", "tree" to "树", "forest" to "森林",
        "root" to "根", "leaf" to "叶子", "branch" to "分支", "level" to "层级",
        "levels" to "层级", "position" to "位置", "positions" to "位置", "direction" to "方向",
        "horizontal" to "水平的", "vertical" to "垂直的", "diagonal" to "对角的",
        "orientation" to "朝向", "scale" to "尺度", "scales" to "尺度", "size" to "尺寸",
        "width" to "宽度", "height" to "高度", "length" to "长度", "area" to "面积",
        "region" to "区域", "regions" to "区域", "boundary" to "边界", "boundaries" to "边界",
        "contour" to "轮廓", "corner" to "角", "center" to "中心", "middle" to "中间",
        "top" to "顶部", "bottom" to "底部", "left" to "左侧", "right" to "右侧",
        "front" to "前部", "back" to "后部", "inside" to "内部", "outside" to "外部",
        "upper" to "上部", "lower" to "下部", "inner" to "内部的", "outer" to "外部的",
        "local" to "局部的", "global" to "全局的", "whole" to "整个", "partial" to "部分的",
        "complete" to "完整的", "incomplete" to "不完整的", "full" to "完整", "empty" to "空",
        "valid" to "有效", "invalid" to "无效", "available" to "可用", "missing" to "缺失",
        "absent" to "缺失", "visible" to "可见", "invisible" to "不可见", "clear" to "清晰",
        "blurry" to "模糊", "sharp" to "锐利", "smooth" to "平滑", "rough" to "粗糙",
        "flat" to "平坦", "curved" to "弯曲的", "straight" to "直的", "circular" to "圆形的",
        "linear" to "线性的", "nonlinear" to "非线性的", "quadratic" to "二次的",
        "convex" to "凸的", "concave" to "凹的", "discrete" to "离散的", "continuous" to "连续的",
        "finite" to "有限的", "infinite" to "无限的", "fixed" to "固定的", "dynamic" to "动态的",
        "static" to "静态的", "adaptive" to "自适应的", "automatic" to "自动的",
        "manual" to "手动的", "efficient" to "高效的", "effective" to "有效的",
        "fast" to "快速", "slow" to "缓慢", "accurate" to "准确的", "precise" to "精确的",
        "correct" to "正确的", "wrong" to "错误的", "crucial" to "关键的", "important" to "重要",
        "essential" to "必要的", "critical" to "关键的", "significant" to "显著的",
        "minor" to "次要的", "common" to "常见的", "rare" to "罕见的", "typical" to "典型的",
        "standard" to "标准的", "original" to "原始的", "modified" to "修改后的",
        "derived" to "派生的", "separate" to "单独的", "combined" to "组合的",
        "single" to "单个", "multiple" to "多个", "individual" to "个体的", "collective" to "集体的",
        "mutual" to "相互的", "respective" to "各自的", "overall" to "总体的",
        "theoretical" to "理论的", "empirical" to "实证的", "practical" to "实用的",
        "formal" to "形式化的", "informal" to "非正式的", "explicit" to "显式的",
        "implicit" to "隐式的", "direct" to "直接的", "indirect" to "间接的",
        "simple" to "简单的", "complex" to "复杂的", "easy" to "容易的", "hard" to "困难的",
        "basic" to "基础的", "advanced" to "高级的", "preliminary" to "初步的",
        "final" to "最终的", "initial" to "初始的", "intermediate" to "中间的",
        "terminal" to "终端的", "sequential" to "顺序的", "parallel" to "并行的",
        "concurrent" to "并发的", "serial" to "串行的", "iterative" to "迭代的",
        "recursive" to "递归的", "hierarchical" to "分层的", "structural" to "结构的",
        "analytical" to "分析的", "computational" to "计算的", "mathematical" to "数学的",
        "physical" to "物理的", "biological" to "生物的", "medical" to "医学的",
        "social" to "社会的", "economic" to "经济的", "natural" to "自然的",
        "artificial" to "人工的", "human" to "人类的", "machine" to "机器", "machines" to "机器",
        "device" to "设备", "devices" to "设备", "component" to "组件", "components" to "组件",
        "module" to "模块", "modules" to "模块", "unit" to "单元", "units" to "单元",
        "procedure" to "过程", "process" to "过程", "algorithm" to "算法", "algorithms" to "算法",
        "code" to "代码", "software" to "软件", "hardware" to "硬件", "interface" to "接口",
        "interfaces" to "接口", "protocol" to "协议", "framework" to "框架", "platform" to "平台",
        "library" to "库", "package" to "包", "class" to "类", "object" to "对象",
        "objects" to "对象", "instance" to "实例", "instances" to "实例", "variable" to "变量",
        "variables" to "变量", "constant" to "常量", "expression" to "表达式",
        "statement" to "语句", "condition" to "条件", "conditions" to "条件", "loop" to "循环",
        "iteration" to "迭代", "exception" to "异常", "error" to "错误", "errors" to "错误",
        "bug" to "缺陷", "failure" to "失败", "failures" to "失败", "success" to "成功",
        "request" to "请求", "requests" to "请求", "response" to "响应", "responses" to "响应",
        "record" to "记录", "records" to "记录", "entry" to "条目", "entries" to "条目",
        "item" to "条目", "items" to "条目", "list" to "列表", "lists" to "列表",
        "array" to "数组", "map" to "映射", "pair" to "对", "tuple" to "元组", "field" to "字段",
        "fields" to "字段", "attribute" to "属性", "attributes" to "属性", "property" to "属性",
        "properties" to "属性", "label" to "标签", "labels" to "标签", "tag" to "标签",
        "tags" to "标签", "annotation" to "标注", "annotations" to "标注", "threshold" to "阈值",
        "thresholds" to "阈值", "margin" to "间隔", "penalty" to "惩罚", "constraint" to "约束",
        "constraints" to "约束", "goal" to "目标", "goals" to "目标", "target" to "目标",
        "targets" to "目标", "aim" to "目的", "purpose" to "目的", "intention" to "意图",
        "criterion" to "准则", "criteria" to "准则", "measure" to "度量", "measures" to "度量",
        "assessment" to "评估", "contrast" to "对比", "analysis" to "分析", "analyses" to "分析",
        "discussion" to "讨论", "argument" to "论点", "arguments" to "论点", "hypothesis" to "假设",
        "hypotheses" to "假设", "assumption" to "假设", "assumptions" to "假设", "claim" to "主张",
        "claims" to "主张", "evidence" to "证据", "observation" to "观察", "observations" to "观察",
        "finding" to "发现", "findings" to "发现", "outcome" to "结果", "outcomes" to "结果",
        "summary" to "摘要", "overview" to "概述", "motivation" to "动机", "contribution" to "贡献",
        "contributions" to "贡献", "novelty" to "新颖性", "limitation" to "局限",
        "limitations" to "局限", "future" to "未来", "challenge" to "挑战", "challenges" to "挑战",
        "opportunity" to "机会", "opportunities" to "机会"
    )
    //endregion

    /** 词典词条总数（短语 + 单词）。 */
    val entryCount: Int get() = phrases.size + words.size

    /** 查单词表，含简单词形还原重试。 */
    private fun lookupWord(lower: String): String? {
        words[lower]?.let { return it }
        val variants = listOf(
            lower.removeSuffix("s"),
            lower.removeSuffix("es"),
            lower.removeSuffix("ed"),
            lower.removeSuffix("ing"),
            lower.removeSuffix("ly"),
            lower.removeSuffix("er"),
            lower.removeSuffix("est")
        )
        for (v in variants) {
            if (v.length >= 3) words[v]?.let { return it }
        }
        // -ing / -ed 去后缀后补 e（如 connect+ed → connect）
        for (stem in listOf(lower.removeSuffix("ing"), lower.removeSuffix("ed"))) {
            if (stem.length >= 3) words["${stem}e"]?.let { return it }
        }
        return null
    }

    private val wordToken = Regex("[A-Za-z0-9][A-Za-z0-9'\\-]*")

    private fun isCjk(ch: Char): Boolean = ch in '\u4e00'..'\u9fa5'

    /**
     * 纯规则词对词参考翻译：分词后短语最长优先匹配，未收录词保留英文原词。
     * 不针对任何具体句子硬编码整句译文。
     */
    private val tokenRegex = Regex("[A-Za-z0-9][A-Za-z0-9'\\-]*|[^A-Za-z0-9\\s]+")
    private val cjkPunctMap = mapOf('.' to '。', ',' to '，', ';' to '；', ':' to '：', '?' to '？', '!' to '！')

    private fun translateWordToken(w: String): String {
        phrases[w.lowercase()]?.let { return it }
        lookupWord(w.lowercase())?.let { return it }
        return w
    }

    private fun isAsciiWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '-' || ch == '\''

    fun translateText(text: String): String {
        if (text.isBlank()) return "（无文本可翻译）"
        // 只收集非空白 token（单词或标点串），杜绝空格混入短语下标导致多词短语错位
        val tokens = tokenRegex.findAll(text).map { it.value }.toList()
        if (tokens.isEmpty()) return text.trim()

        fun isWordTok(t: String): Boolean = t.firstOrNull()?.let { it.isLetterOrDigit() } == true

        val outSegments = ArrayList<Pair<Boolean, String>>() // first: isTranslatedChineseOrWordSegment, second: 文本
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (!isWordTok(tok)) {
                // 标点符号块：若是英文句内标点则映射为中文标点紧贴前文，其他保留
                val mapped = buildString {
                    for (c in tok) append(cjkPunctMap[c] ?: c)
                }
                outSegments.add(false to mapped)
                i++
                continue
            }

            // 短语最长优先匹配：只在连续的“单词 token”之间拼接，不跨标点，不把空格算入
            var matchedPhrase: String? = null
            var phraseLen = 0
            val maxPhrase = minOf(3, tokens.size - i)
            outer@ for (len in maxPhrase downTo 2) {
                for (k in 0 until len) {
                    if (!isWordTok(tokens[i + k])) continue@outer
                }
                val key = (0 until len).joinToString(" ") { tokens[i + it].lowercase() }
                val hit = phrases[key]
                if (hit != null) {
                    matchedPhrase = hit
                    phraseLen = len
                    break@outer
                }
            }

            if (matchedPhrase != null) {
                outSegments.add(true to matchedPhrase!!)
                i += phraseLen
            } else {
                val translated = lookupWord(tok.lowercase()) ?: tok
                outSegments.add(true to translated)
                i++
            }
        }

        val sb = StringBuilder()
        for ((isSeg, seg) in outSegments) {
            if (seg.isEmpty()) continue
            val prev = sb.lastOrNull()
            if (prev == null) {
                sb.append(seg)
                continue
            }
            val prevPunct = cjkPunctMap.values.contains(prev) || "，。；：？！.、)".contains(prev)
            val curIsPunct = seg.length == 1 && (cjkPunctMap.values.contains(seg[0]) || "，。；：？！.、)".contains(seg[0]))
            when {
                prevPunct && prev == '(' -> sb.append(seg)
                seg.first() == '(' || seg.first() == '（' -> sb.append(seg)
                curIsPunct || seg.first().let { cjkPunctMap.values.contains(it) } -> sb.append(seg)
                prevCn(prev) && segCn(seg.first()) -> sb.append(seg)
                isAsciiWordChar(prev) && isAsciiWordChar(seg.first()) -> sb.append(' ').append(seg)
                prevCn(prev) || segCn(seg.first()) -> sb.append(' ').append(seg)
                else -> sb.append(' ').append(seg)
            }
        }
        val prefix = "[本地离线词对词参考] "
        return (prefix + sb.toString().replace(Regex("\\s+"), " ").trim()).trim()
    }

    private fun prevCn(ch: Char): Boolean = isCjk(ch)
    private fun segCn(ch: Char): Boolean = isCjk(ch)

}

class LocalOfflineTranslator(private val context: Context) : TranslatorEngine {
    override val name: String = "本地离线词典"
    override suspend fun translate(text: String): String {
        if (text.isBlank()) return "（无文本可翻译）"
        return "[本地离线词对词参考] " + LocalLexiconEngine.translateText(text)
    }
}

class ApiTranslator(private val context: Context) : TranslatorEngine {
    override val name: String = "API 大模型"

    override suspend fun translate(text: String): String = withContext(Dispatchers.IO) {
        val baseUrl = ApiSettings.getBaseUrl(context).trim().removeSuffix("/")
        val apiKey = ApiSettings.getApiKey(context).trim()
        val model = ApiSettings.getModel(context).trim().ifEmpty { "gpt-4o-mini" }
        if (apiKey.isEmpty()) {
            throw IllegalStateException("尚未填写 API Key：请在顶部「API 设置」中填写接口密钥，或切换到本地离线词典翻译。")
        }
        if (baseUrl.isEmpty()) {
            throw IllegalStateException("尚未配置 API 地址：请在「API 设置」中填写 OpenAI 兼容接口地址，或切换到本地离线词典。")
        }
        val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"

        val messages = JSONArray()
        messages.put(JSONObject().apply {
            put("role", "system")
            put("content", "你是专业学术论文翻译引擎，把用户给出的英文论文片段准确流畅地翻译成中文，保留专业术语，只输出译文不要解释。")
        })
        messages.put(JSONObject().apply {
            put("role", "user")
            put("content", text)
        })
        val body = JSONObject().apply {
            put("model", model)
            put("messages", messages)
        }

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 40000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            conn.outputStream.use { out ->
                out.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errSummary = conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(300).orEmpty()
                throw IOException("API 请求失败（HTTP $code）：${errSummary.ifEmpty { "无详细错误信息" }}")
            }
            val respText = conn.inputStream.bufferedReader().use { it.readText() }
            val resp = JSONObject(respText)
            val content = resp.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
            content.trim().ifEmpty { "（API 返回空译文）" }
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * 本地混元翻译管理（默认全部走腾讯混元 Hy-MT 本地离线模型）：
 * - SQLite 缓存优先，命中秒开（缓存前缀 v2:hymt，与旧词典缓存隔离，并区分目标语言设置）。
 * - 保留 ApiTranslator / ApiSettings / LocalOfflineTranslator 源码不删，供后续接入 API 时使用；当前 API 不启用、不暴露入口。
 */
object TranslationManager {
    /**
     * 统一翻译入口：按 QwenMtConfig 中选择的引擎分流到阿里云 Qwen-MT 或本地混元模型。
     * Qwen-MT 分支自动附加术语 terms、翻译记忆 tm_list、领域提示 domains，并读写本地缓存。
     */
    suspend fun translateSmart(
        context: Context,
        text: String,
        onStatus: ((String) -> Unit)? = null,
        onPartial: ((String) -> Unit)? = null
    ): Pair<String, String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return "" to ""
        if (com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.getEngineMode(context) ==
            com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode.HYMT_LOCAL
        ) {
            return translateLocal(context, text, onStatus, onPartial)
        }
        val model = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.getModel(context)
        val termsEnabled = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isTermsEnabled(context)
        val termsFp = if (termsEnabled) com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore.termsFingerprint(context) else 0
        val paperCtxOn = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isPaperContextEnabled(context)
        val cacheKey = com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder.cacheKey(model, trimmed, termsEnabled, termsFp) + ":pc" + if (paperCtxOn) "1" else "0"
        val engineLabel = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.engineBadgeLabel(model)

        val cached = withContext(Dispatchers.IO) {
            runCatching { IndexDatabase.get(context).getCachedTranslation(cacheKey) }.getOrNull()
        }
        if (!cached.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore.recordTranslatedPair(context, trimmed, cached) }
            }
            return engineLabel to cached
        }
        onStatus?.invoke("Qwen-MT 正在连接…")
        val result = com.guzifeng.oppowrite.translate.qwenmt.QwenMtTranslator.translate(context, trimmed, onPartial)
        if (result.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { IndexDatabase.get(context).putCachedTranslation(cacheKey, trimmed, result, engineLabel) }
                runCatching { com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore.recordTranslatedPair(context, trimmed, result) }
            }
        }
        return engineLabel to result
    }

    private const val ENGINE_LABEL = "混元本地"

    suspend fun translate(
        context: Context,
        text: String,
        mode: TranslateMode = TranslateMode.LOCAL
    ): Pair<String, String> = translateLocal(context, text)

    /**
     * 走腾讯混元本地模型的翻译接口。
     * @param onStatus 后台阶段提示（如「正在加载本地模型…」），后台线程回调，UI 需 post 到主线程
     * @param onPartial 流式部分译文，后台线程回调，UI 需 post 到主线程
     */
    private fun localEnhShortHash(input: String): String = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrDefault(input.hashCode().toString())

    suspend fun translateLocal(
        context: Context,
        text: String,
        onStatus: ((String) -> Unit)? = null,
        onPartial: ((String) -> Unit)? = null
    ): Pair<String, String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return (ENGINE_LABEL to "（无文本可翻译）")
        val langTag = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.targetLangCode() ?: "auto"
        val enhanceOn = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isLocalEnhanceEnabled(context)
        val localEnhancement = if (enhanceOn) {
            runCatching {
                val ctxStore = com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
                val terms = if (com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isTermsEnabled(context)) {
                    com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder.selectTerms(
                        trimmed, ctxStore.getCustomTerms(context), maxCount = 6
                    )
                } else emptyList()
                val useContext = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isPaperContextEnabled(context) ||
                    com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig.isTmEnabled(context)
                val hint = if (useContext) ctxStore.pageContextProvider?.invoke() else null
                val ctxText = if (hint != null) {
                    hint.precedingText.ifBlank {
                        com.guzifeng.oppowrite.translate.hymt.HyMtPrompt.firstCompleteSentence(hint.abstractSnippet, 220)
                    }.take(720)
                } else ""
                val en = com.guzifeng.oppowrite.translate.hymt.HyMtPrompt.EnhancementInput(terms, ctxText)
                if (en.terms.isEmpty() && en.contextText.isEmpty()) null else en
            }.getOrNull()
        } else null
        val cacheKey = if (localEnhancement != null) {
            val fpInput = localEnhancement.terms.joinToString("|") { "${it.first}=${it.second}" } + "#" + localEnhancement.contextText
            "v4:hymt-enh:$langTag:${localEnhShortHash(fpInput)}:$trimmed"
        } else {
            "v2:hymt:$langTag:$trimmed"
        }

        val cachedLocal = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { IndexDatabase.get(context).getCachedTranslation(cacheKey) }.getOrNull()
        }
        if (!cachedLocal.isNullOrBlank()) {
            return ENGINE_LABEL to cachedLocal
        }

        // 订阅引擎阶段状态（LOADING/WARMING/TRANSLATING），同步转发给浮窗提示
        val statusJob = onStatus?.let { cb ->
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                try {
                    com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.status.collect { st ->
                        when (st.phase) {
                            com.guzifeng.oppowrite.translate.hymt.HyMtPhase.SEARCHING,
                            com.guzifeng.oppowrite.translate.hymt.HyMtPhase.LOADING,
                            com.guzifeng.oppowrite.translate.hymt.HyMtPhase.WARMING,
                            com.guzifeng.oppowrite.translate.hymt.HyMtPhase.IMPORTING,
                            com.guzifeng.oppowrite.translate.hymt.HyMtPhase.DOWNLOADING -> cb(st.message)
                            else -> Unit
                        }
                    }
                } catch (_: Throwable) {}
            }
        }

        try {
            val result = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.translate(context, trimmed, onPartial, localEnhancement).text
            if (result.isNotBlank()) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { IndexDatabase.get(context).putCachedTranslation(cacheKey, trimmed, result, ENGINE_LABEL) }
            }
            }
            return ENGINE_LABEL to result
        } finally {
            statusJob?.cancel()
        }
    }
}
