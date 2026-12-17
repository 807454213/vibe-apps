package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import local.reply.assistant.Ui.add

class DemoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = Ui.screen(this, "先体验一下", "本地演示 · 不读取微信，也不会调用模型。")
        val chat = Ui.card(this).apply { background = Ui.shape(Ui.soft, 22, context = context) }
        chat.add(Ui.text(this, "朋友：周末想出去走走，有什么推荐吗？", 15f))
        chat.add(Ui.text(this, "我：想去哪种地方呀？", 15f, Ui.orange), 12)
        chat.add(Ui.text(this, "朋友：想找个轻松点的，最近有点累。", 15f), 12)
        body.add(chat, 24)
        body.add(Ui.text(this, "选一个接话思路", 19f, bold = true), 24)
        val input = Ui.field(this, "这里模拟微信输入框")
        Ui.sampleReplies().forEachIndexed { index, reply ->
            val card = Ui.suggestion(this, reply, index, {}, {})
            card.contentDescription = "${reply.topic}，${reply.text}，点选填入"
            card.setOnClickListener {
                if (input.text.isNotEmpty()) AlertDialog.Builder(this).setTitle("替换现有草稿？")
                    .setMessage("演示输入框里已有文字。确认后才会替换。")
                    .setNegativeButton("保留草稿", null).setPositiveButton("替换草稿") { _, _ -> input.setText(reply.text); input.setSelection(input.length()) }.show()
                else { input.setText(reply.text); input.setSelection(input.length()) }
            }
            card.setOnLongClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("小句演示", reply.text))
                Toast.makeText(this, "已复制演示回复", Toast.LENGTH_SHORT).show(); true
            }
            body.add(card, 12)
        }
        body.add(Ui.text(this, "点选填入 · 长按复制 · 发送由你自己完成", 13f, Ui.muted), 14)
        body.add(input, 12)
        body.add(Ui.button(this, "返回首页", false) { finish() }, 20)
    }
}
