package com.example.tacker.ui.tracking

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import com.example.tacker.TrackStorage
import com.example.tacker.databinding.FragmentTrackingHistoryBinding
import com.example.tacker.databinding.ItemTrackHistoryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class TrackingHistoryFragment : Fragment() {

    private var _binding: FragmentTrackingHistoryBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTrackingHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadHistory()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun loadHistory() {
        val tracks = TrackStorage.listTracks(requireContext())
        if (tracks.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.historyList.visibility = View.GONE
            return
        }

        val adapter = object : ArrayAdapter<TrackStorage.TrackSummary>(
            requireContext(),
            0,
            tracks
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)!!
                val bindingItem = if (convertView == null) {
                    ItemTrackHistoryBinding.inflate(layoutInflater, parent, false)
                } else {
                    ItemTrackHistoryBinding.bind(convertView)
                }
                bindingItem.trackName.text = item.name

                val startFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                val durationMs = item.endTime - item.startTime
                val mins = TimeUnit.MILLISECONDS.toMinutes(durationMs)
                val secs = TimeUnit.MILLISECONDS.toSeconds(durationMs) % 60
                val distance = if (item.distanceMeters >= 1000f) {
                    "%.2f km".format(item.distanceMeters / 1000f)
                } else {
                    "%.0f m".format(item.distanceMeters)
                }

                bindingItem.trackMeta.text =
                    "${startFmt.format(Date(item.startTime))} · $distance · ${item.pointsCount} pts · ${mins}m ${secs}s"
                return bindingItem.root
            }
        }

        binding.emptyState.visibility = View.GONE
        binding.historyList.visibility = View.VISIBLE
        binding.historyList.adapter = adapter

        binding.historyList.setOnItemClickListener { _, _, position, _ ->
            val item = tracks[position]
            showDetailDialog(item)
        }

        binding.historyList.setOnItemLongClickListener { _, _, position, _ ->
            val item = tracks[position]
            AlertDialog.Builder(requireContext())
                .setTitle("Delete track?")
                .setMessage("Remove ${item.name}?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    TrackStorage.deleteTrack(requireContext(), item.id)
                    loadHistory()
                }
                .show()
            true
        }
    }

    private fun showDetailDialog(track: TrackStorage.TrackSummary) {
        val durationMs = track.endTime - track.startTime
        val mins = TimeUnit.MILLISECONDS.toMinutes(durationMs)
        val secs = TimeUnit.MILLISECONDS.toSeconds(durationMs) % 60
        val distance = if (track.distanceMeters >= 1000f) {
            "%.2f km".format(track.distanceMeters / 1000f)
        } else {
            "%.0f m".format(track.distanceMeters)
        }

        AlertDialog.Builder(requireContext())
            .setTitle(track.name)
            .setMessage(
                """
GPX ${TrackStorage.GPX_VERSION}
Distance: $distance
Duration: ${mins}m ${secs}s
Points: ${track.pointsCount}
File: ${track.gpxPath}
""".trimIndent()
            )
            .setNegativeButton("Close", null)
            .setPositiveButton("Open GPX") { _, _ ->
                openGpx(track.gpxPath)
            }
            .show()
    }

    private fun openGpx(path: String) {
        val file = java.io.File(path)
        if (!file.exists()) {
            AlertDialog.Builder(requireContext())
                .setMessage("File missing:\n$path")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            requireContext(),
            "${requireContext().packageName}.fileprovider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/gpx+xml")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            AlertDialog.Builder(requireContext())
                .setMessage("No app found to open GPX.\nFile at:\n$path")
                .setPositiveButton("OK", null)
                .show()
        }
    }
}
