package com.guzifeng.oppowrite

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** 主界面骨架（由主 agent 实现完整阅读器与索引侧栏，子 agent 禁止修改）。 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "墨迹论文 InkIndex 工程骨架" })
    }
}
