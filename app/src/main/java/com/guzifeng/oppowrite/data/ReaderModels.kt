package com.guzifeng.oppowrite.data

/** 笔记/文献标签：名称 + 圆点颜色（ARGB Int）。 */
data class NoteTag(
    val id: String,
    val name: String,
    val color: Int
)

/** PDF 页书签。pageIndex 为 0 基页码。 */
data class DocBookmark(
    val id: String,
    val pageIndex: Int,
    val title: String,
    val createdAt: Long = System.currentTimeMillis()
)

/** PDF 目录大纲树节点（level 从 0 开始；key 用于展开状态记忆）。 */
data class OutlineNode(
    val key: String,
    val title: String,
    val pageIndex: Int,
    val level: Int,
    val children: List<OutlineNode> = emptyList()
)

/** 纯 Kotlin 目录树工具（JVM 可单测）。 */
object OutlineLogic {

    /** 按展开 key 集扁平化可见节点。 */
    fun flatten(nodes: List<OutlineNode>, expandedKeys: Set<String>): List<OutlineNode> {
        val out = ArrayList<OutlineNode>()
        fun walk(list: List<OutlineNode>) {
            for (n in list) {
                out.add(n)
                if (n.children.isNotEmpty() && expandedKeys.contains(n.key)) walk(n.children)
            }
        }
        walk(nodes)
        return out
    }

    fun allKeys(nodes: List<OutlineNode>): Set<String> {
        val out = LinkedHashSet<String>()
        fun walk(list: List<OutlineNode>) {
            for (n in list) {
                out.add(n.key)
                if (n.children.isNotEmpty()) walk(n.children)
            }
        }
        walk(nodes)
        return out
    }

    fun topLevelKeys(nodes: List<OutlineNode>): Set<String> = nodes.map { it.key }.toSet()

    /** 找出当前页码所属的目录节点（最后一个 pageIndex <= currentPage 的节点，优先更深匹配的子章节）。 */
    fun activeKeyForPage(nodes: List<OutlineNode>, currentPage: Int): String? {
        var bestKey: String? = null
        var bestPage = -1
        fun walk(list: List<OutlineNode>) {
            for (n in list) {
                if (n.pageIndex <= currentPage && n.pageIndex >= bestPage) {
                    bestPage = n.pageIndex
                    bestKey = n.key
                }
                if (n.children.isNotEmpty() && n.pageIndex <= currentPage + 1) walk(n.children)
            }
        }
        walk(nodes)
        return bestKey
    }
}
