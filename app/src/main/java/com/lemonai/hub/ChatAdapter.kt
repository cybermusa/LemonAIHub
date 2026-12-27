package com.lemonai.hub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import java.io.File

class ChatAdapter(
    private val items: MutableList<ChatMessage>,
    private val onZipClicked: (File) -> Unit
) : RecyclerView.Adapter<ChatAdapter.MsgViewHolder>() {

    class MsgViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val userContainer: LinearLayout = view.findViewById(R.id.userContainer)
        val tvUserText: TextView = view.findViewById(R.id.tvUserText)
        val aiContainer: LinearLayout = view.findViewById(R.id.aiContainer)
        val tvAiSender: TextView = view.findViewById(R.id.tvAiSender)
        val tvAiText: TextView = view.findViewById(R.id.tvAiText)
        val btnCopyMsg: TextView = view.findViewById(R.id.btnCopyMsg)
        val zipCard: LinearLayout = view.findViewById(R.id.zipCard)
        val tvZipTitle: TextView = view.findViewById(R.id.tvZipTitle)
        val tvZipSubtitle: TextView = view.findViewById(R.id.tvZipSubtitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_chat_message, parent, false)
        return MsgViewHolder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: MsgViewHolder, position: Int) {
        val msg = items[position]
        if (msg.isUser) {
            holder.userContainer.visibility = View.VISIBLE
            holder.aiContainer.visibility = View.GONE
            holder.tvUserText.text = msg.text
        } else {
            holder.userContainer.visibility = View.GONE
            holder.aiContainer.visibility = View.VISIBLE
            holder.tvAiSender.text = msg.senderLabel
            holder.tvAiText.text = msg.text

            holder.btnCopyMsg.setOnClickListener {
                val cm = holder.itemView.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("LimeAI", msg.text))
                Toast.makeText(holder.itemView.context, "Copied", Toast.LENGTH_SHORT).show()
            }

            if (msg.zipFile != null && msg.zipFile.exists()) {
                holder.zipCard.visibility = View.VISIBLE
                holder.tvZipTitle.text = msg.zipFile.name
                holder.tvZipSubtitle.text = "${msg.zipFileCount} file(s) packaged. Tap to open or share."
                holder.zipCard.setOnClickListener { onZipClicked(msg.zipFile) }
            } else {
                holder.zipCard.visibility = View.GONE
            }
        }
    }

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        notifyItemInserted(items.size - 1)
    }

    fun clearAll() {
        items.clear()
        notifyDataSetChanged()
    }
}
