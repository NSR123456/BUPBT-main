package com.example.tacker.ui.pois

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.tacker.Poi
import com.example.tacker.PoiStore
import com.example.tacker.databinding.FragmentPoisBinding
import com.example.tacker.databinding.ItemPoiBinding
import androidx.navigation.fragment.findNavController
import androidx.core.os.bundleOf
import com.example.tacker.R


class PoiFragment : Fragment() {

    private var _binding: FragmentPoisBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPoisBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val pois = PoiStore.getAll(requireContext())
        if (pois.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.poiList.visibility = View.GONE
        } else {
            binding.emptyState.visibility = View.GONE
            binding.poiList.apply {
                layoutManager = LinearLayoutManager(requireContext())
                adapter = PoiAdapter(
                    requireContext(),
                    pois.toMutableList(),
                    onClick = { poi ->
                        val navController = findNavController()
                        navController.previousBackStackEntry
                            ?.savedStateHandle
                            ?.set("poi_center", bundleOf("lat" to poi.lat, "lon" to poi.lon))
                        navController.popBackStack(R.id.nav_home, inclusive = false)
                    },
                    onDelete = {
                        binding.poiList.adapter = PoiAdapter(
                            requireContext(),
                            PoiStore.getAll(requireContext()).toMutableList(),
                            onClick = { poi ->
                                val navController = findNavController()
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("poi_center", bundleOf("lat" to poi.lat, "lon" to poi.lon))
                                navController.popBackStack(R.id.nav_home, inclusive = false)
                            },
                            onDelete = { /* no-op */ }
                        )
                        if (PoiStore.getAll(requireContext()).isEmpty()) {
                            binding.emptyState.visibility = View.VISIBLE
                            binding.poiList.visibility = View.GONE
                        }
                    }
                )
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

private class PoiAdapter(
    private val context: android.content.Context,
    private val items: MutableList<Poi>,
    private val onClick: (Poi) -> Unit,
    private val onDelete: (Long) -> Unit
) :
    RecyclerView.Adapter<PoiAdapter.VH>() {

    class VH(val binding: ItemPoiBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemPoiBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.binding.poiName.text = item.name
        holder.binding.poiCoords.text = "%.5f, %.5f".format(item.lat, item.lon)
        holder.binding.poiDesc.text = item.description ?: "No description"
        holder.binding.root.setOnClickListener { onClick(item) }
        holder.binding.poiDelete.setOnClickListener {
            PoiStore.remove(context, item.id)
            val idx = holder.adapterPosition
            if (idx != RecyclerView.NO_POSITION) {
                items.removeAt(idx)
                notifyItemRemoved(idx)
            }
            onDelete(item.id)
        }
    }
}
