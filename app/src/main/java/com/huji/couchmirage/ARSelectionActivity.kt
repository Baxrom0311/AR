package com.huji.couchmirage

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.huji.couchmirage.catalog.CelestialBody
import com.huji.couchmirage.catalog.FirebaseRepository
import java.util.Locale

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class ARSelectionActivity : AppCompatActivity() {

    private val tag = "ARSelectionActivity"
    private val maxSelectableItems = 5

    @Inject
    lateinit var repository: FirebaseRepository
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnCompare: Button
    private lateinit var selectedCountText: TextView

    private val selectedItemIds = mutableSetOf<String>()
    private var allItems = listOf<CelestialBody>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        try {
            setContentView(R.layout.activity_ar_selection)
            
            recyclerView = findViewById(R.id.recycler_view)
            progressBar = findViewById(R.id.progress_bar)
            btnCompare = findViewById(R.id.btn_compare)
            selectedCountText = findViewById(R.id.selected_count)

            recyclerView.layoutManager = LinearLayoutManager(this)

            btnCompare.setOnClickListener {
                if (selectedItemIds.size < 2) {
                    Toast.makeText(this, R.string.ar_selection_min_two, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                openARCompare()
            }

            findViewById<View>(R.id.btn_back)?.setOnClickListener { finish() }

            updateSelectedCount()
            loadAllItems()
        } catch (e: Exception) {
            android.util.Log.e(tag, "Failed to initialize AR selection", e)
            Toast.makeText(
                this,
                getString(R.string.error_happened_with_message, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    private fun loadAllItems() {
        progressBar.visibility = View.VISIBLE
        
        // Load all celestial bodies (minimal data - name, radius only needed for display)
        repository.getAllCelestialBodies(
            onSuccess = { items ->
                progressBar.visibility = View.GONE
                allItems = items // Show all items (radius may be 0 for some categories)
                setupAdapter()
            },
            onError = { e ->
                progressBar.visibility = View.GONE
                Toast.makeText(
                    this,
                    getString(R.string.error_generic_with_message, e.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    private fun setupAdapter() {
        recyclerView.adapter = SelectionAdapter(allItems) { itemId, isChecked ->
            updateSelection(itemId, isChecked)
        }
    }

    private fun updateSelection(itemId: String, isChecked: Boolean): Boolean {
        if (isChecked) {
            if (!selectedItemIds.contains(itemId) && selectedItemIds.size >= maxSelectableItems) {
                Toast.makeText(
                    this,
                    getString(R.string.ar_selection_max_items, maxSelectableItems),
                    Toast.LENGTH_SHORT
                ).show()
                return false
            }
            selectedItemIds.add(itemId)
        } else {
            selectedItemIds.remove(itemId)
        }
        updateSelectedCount()
        return true
    }

    private fun updateSelectedCount() {
        selectedCountText.text = getString(
            R.string.selected_count_format,
            selectedItemIds.size,
            maxSelectableItems
        )
        btnCompare.isEnabled = selectedItemIds.size >= 2
    }

    private fun openARCompare() {
        val selectedBodies = allItems.filter { selectedItemIds.contains(it.id) }
        if (selectedBodies.size < 2) {
            Toast.makeText(this, R.string.ar_selection_min_two, Toast.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(this, ARCompareActivity::class.java).apply {
            putStringArrayListExtra("item_ids", ArrayList(selectedBodies.map { it.id }))
            putStringArrayListExtra("item_names", ArrayList(selectedBodies.map { it.name }))
        }
        startActivity(intent)
    }

    // Adapter
    inner class SelectionAdapter(
        private val items: List<CelestialBody>,
        private val onItemChecked: (String, Boolean) -> Boolean
    ) : RecyclerView.Adapter<SelectionAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val checkbox: CheckBox = view.findViewById(R.id.checkbox)
            val name: TextView = view.findViewById(R.id.item_name)
            val radius: TextView = view.findViewById(R.id.item_radius)
            val category: TextView = view.findViewById(R.id.item_category)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_ar_selectable, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            
            holder.name.text = item.name
            holder.radius.text = formatRadius(item.radius)
            holder.category.text = item.category

            holder.checkbox.setOnCheckedChangeListener(null)
            holder.checkbox.isChecked = selectedItemIds.contains(item.id)
            lateinit var listener: android.widget.CompoundButton.OnCheckedChangeListener
            listener = android.widget.CompoundButton.OnCheckedChangeListener { _, isChecked ->
                val accepted = onItemChecked(item.id, isChecked)
                if (!accepted) {
                    holder.checkbox.setOnCheckedChangeListener(null)
                    holder.checkbox.isChecked = selectedItemIds.contains(item.id)
                    holder.checkbox.setOnCheckedChangeListener(listener)
                }
            }
            holder.checkbox.setOnCheckedChangeListener(listener)

            holder.itemView.setOnClickListener {
                holder.checkbox.toggle()
            }
        }

        override fun getItemCount() = items.size

        private fun formatRadius(radius: Double): String {
            return when {
                radius >= 1_000_000 -> String.format(Locale.getDefault(), "%.1f mln km", radius / 1_000_000)
                radius >= 1000 -> String.format(Locale.getDefault(), "%.0f km", radius)
                else -> String.format(Locale.getDefault(), "%.1f km", radius)
            }
        }
    }
}
