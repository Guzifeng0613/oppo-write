package com.guzifeng.oppowrite.ui

/**
 * 右侧索引栏卡片列表增量 Diff 规划（纯 Kotlin，无 Android 依赖，可单测）。
 *
 * 避免每次点击高亮、换色、保存笔记、删除时都 removeAllViews() 并同步重建全部卡片 View。
 */
object SidebarDiff {

    data class Plan(
        val toRemoveIds: List<String>,
        val toCreateIds: List<String>,
        /** true 表示顺序发生变化，需要对容器做一次 reorder；false 表示顺序未变，绝对不要 removeAllViews() */
        val needsReorder: Boolean,
        val newOrder: List<String>
    )

    fun plan(existingOrder: List<String>, incomingIds: List<String>): Plan {
        // 去重保护：避免数据异常重复 ID 导致 View 重复 add 抛 IllegalStateException
        val uniqueNew = ArrayList<String>(incomingIds.size)
        val seen = HashSet<String>(incomingIds.size * 2)
        for (id in incomingIds) {
            if (seen.add(id)) uniqueNew.add(id)
        }
        val newSet = HashSet(uniqueNew)
        val existingSet = HashSet(existingOrder)
        val toRemove = existingOrder.filter { it !in newSet }.distinct()
        val toCreate = uniqueNew.filter { it !in existingSet }

        val sameOrder = existingOrder == uniqueNew
        return Plan(
            toRemoveIds = toRemove,
            toCreateIds = toCreate,
            needsReorder = !sameOrder,
            newOrder = uniqueNew
        )
    }
}
