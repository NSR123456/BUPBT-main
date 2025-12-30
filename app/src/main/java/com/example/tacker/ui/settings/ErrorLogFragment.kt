package com.example.tacker.ui.settings

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.tacker.ErrorLog
import com.example.tacker.NetworkUtils
import com.example.tacker.R
import com.example.tacker.databinding.FragmentErrorLogBinding
import com.example.tacker.databinding.ItemErrorLogBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fragment to display error logs for debugging tracking issues.
 */
class ErrorLogFragment : Fragment() {

    private var _binding: FragmentErrorLogBinding? = null
    private val binding get() = _binding!!
    
    private val adapter = ErrorLogAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() {
            refreshData()
            handler.postDelayed(this, 5000L)  // Refresh every 5 seconds
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentErrorLogBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.errorRecycler.adapter = adapter
        binding.errorRecycler.layoutManager = LinearLayoutManager(requireContext())

        binding.clearButton.setOnClickListener {
            ErrorLog.clear()
            refreshData()
            Toast.makeText(requireContext(), "Error log cleared", Toast.LENGTH_SHORT).show()
        }

        binding.shareButton.setOnClickListener {
            shareErrorLog()
        }

        refreshData()
        updateNetworkStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun refreshData() {
        val b = _binding ?: return
        
        val errors = ErrorLog.getAll()
        adapter.submitList(errors)
        
        val count = errors.size
        b.errorCountText.text = when {
            count == 0 -> "No errors logged"
            count == 1 -> "1 error logged"
            else -> "$count errors logged"
        }
        
        b.emptyText.isVisible = errors.isEmpty()
        b.errorRecycler.isVisible = errors.isNotEmpty()
        b.shareButton.isVisible = errors.isNotEmpty()
        b.clearButton.isEnabled = errors.isNotEmpty()
        
        updateNetworkStatus()
    }

    private fun updateNetworkStatus() {
        val b = _binding ?: return
        
        val connected = NetworkUtils.isNetworkAvailable()
        val connType = NetworkUtils.getConnectionType()
        
        b.networkStatusText.text = if (connected) {
            "Network: Connected ($connType)"
        } else {
            "Network: Disconnected"
        }
        
        b.networkIndicator.setBackgroundResource(
            if (connected) R.drawable.live_indicator_green else R.drawable.live_indicator_red
        )
    }

    private fun shareErrorLog() {
        val log = ErrorLog.getFormatted()
        if (log.isBlank()) {
            Toast.makeText(requireContext(), "No errors to share", Toast.LENGTH_SHORT).show()
            return
        }
        
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Tacker Error Log")
            putExtra(Intent.EXTRA_TEXT, "=== Tacker Error Log ===\n\n$log")
        }
        startActivity(Intent.createChooser(shareIntent, "Share error log via"))
    }

    // ============= Adapter =============
    
    private class ErrorLogAdapter : RecyclerView.Adapter<ErrorLogAdapter.ViewHolder>() {
        
        private var items: List<ErrorLog.ErrorEntry> = emptyList()
        private val dateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        
        fun submitList(newItems: List<ErrorLog.ErrorEntry>) {
            items = newItems
            notifyDataSetChanged()
        }
        
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemErrorLogBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }
        
        override fun getItemCount() = items.size
        
        inner class ViewHolder(
            private val binding: ItemErrorLogBinding
        ) : RecyclerView.ViewHolder(binding.root) {
            
            fun bind(entry: ErrorLog.ErrorEntry) {
                binding.tagText.text = entry.tag
                binding.messageText.text = entry.message
                binding.timestampText.text = dateFormat.format(Date(entry.timestamp))
                
                if (entry.details != null) {
                    binding.detailsText.text = entry.details
                    binding.detailsText.visibility = View.VISIBLE
                } else {
                    binding.detailsText.visibility = View.GONE
                }
                
                // Toggle details on click
                binding.root.setOnClickListener {
                    if (entry.details != null) {
                        binding.detailsText.visibility = 
                            if (binding.detailsText.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                }
            }
        }
    }
}
