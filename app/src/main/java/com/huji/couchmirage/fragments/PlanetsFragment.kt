package com.huji.couchmirage.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.huji.couchmirage.R
import com.huji.couchmirage.catalog.CelestialBody
import com.huji.couchmirage.catalog.ItemDetailsActivity
import com.huji.couchmirage.catalog.ItemRecyclerAdapter
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class PlanetsFragment : Fragment() {

    private val viewModel: PlanetsViewModel by viewModels()
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyContainer: LinearLayout

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_list, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        // Set header
        view.findViewById<TextView>(R.id.header_title).text = getString(R.string.header_planets)
        view.findViewById<TextView>(R.id.header_subtitle).text = getString(R.string.subtitle_planets)
        
        recyclerView = view.findViewById(R.id.recycler_view)
        progressBar = view.findViewById(R.id.progress_bar)
        emptyContainer = view.findViewById(R.id.empty_container)
        
        recyclerView.layoutManager = GridLayoutManager(requireContext(), 2)
        observeUiState()
        viewModel.loadPlanets()
    }

    private fun observeUiState() {
        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            when (state) {
                PlanetsUiState.Loading -> {
                    progressBar.visibility = View.VISIBLE
                    emptyContainer.visibility = View.GONE
                    recyclerView.visibility = View.GONE
                }
                PlanetsUiState.Empty -> {
                    progressBar.visibility = View.GONE
                    emptyContainer.visibility = View.VISIBLE
                    recyclerView.visibility = View.GONE
                }
                is PlanetsUiState.Success -> {
                    progressBar.visibility = View.GONE
                    emptyContainer.visibility = View.GONE
                    recyclerView.visibility = View.VISIBLE
                    setupRecyclerView(state.items)
                }
                is PlanetsUiState.Error -> {
                    progressBar.visibility = View.GONE
                    if (recyclerView.adapter == null) {
                        emptyContainer.visibility = View.VISIBLE
                        recyclerView.visibility = View.GONE
                    }
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.error_with_message, state.message),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun setupRecyclerView(items: List<CelestialBody>) {
        val adapter = ItemRecyclerAdapter(items) { item ->
            val intent = Intent(requireContext(), ItemDetailsActivity::class.java).apply {
                putExtra(ItemDetailsActivity.EXTRA_ITEM_ID, item.id)
                putExtra(ItemDetailsActivity.EXTRA_ITEM, item)
            }
            startActivity(intent)
        }
        recyclerView.adapter = adapter
    }
}
