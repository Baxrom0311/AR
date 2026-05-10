package com.huji.couchmirage.catalog

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.huji.couchmirage.R

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class CategoryActivity : AppCompatActivity() {

    private val TAG = "CategoryActivity"
    @Inject
    lateinit var repository: FirebaseRepository
    
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorTextView: TextView
    private lateinit var titleTextView: TextView
    private lateinit var adapter: ItemRecyclerAdapter
    
    private var categoryId: String? = null
    private var categoryName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_category)

        // Get Intent data
        categoryId = intent.getStringExtra("CATEGORY_ID")
        categoryName = intent.getStringExtra("CATEGORY_NAME")
        
        // Setup UI
        recyclerView = findViewById(R.id.recycler_view)
        progressBar = findViewById(R.id.progressBar)
        errorTextView = findViewById(R.id.errorTextView)
        titleTextView = findViewById(R.id.category_title)
        recyclerView.visibility = View.GONE
        errorTextView.visibility = View.GONE
        
        titleTextView.text = categoryName ?: getString(R.string.category_placeholder)
        
        findViewById<View>(R.id.btn_back).setOnClickListener {
            finish()
        }
        
        // RecyclerView
        recyclerView.layoutManager = GridLayoutManager(this, 2)
        
        // Load Data
        val id = categoryId
        if (!id.isNullOrBlank()) {
            loadCelestialBodies(id)
        } else {
            showError(getString(R.string.category_id_not_found))
        }
    }
    
    private fun loadCelestialBodies(categoryId: String) {
        progressBar.visibility = View.VISIBLE
        
        repository.getCelestialBodiesByCategory(
            categoryId,
            onSuccess = { items ->
                progressBar.visibility = View.GONE
                if (items.isEmpty()) {
                    showError(getString(R.string.category_empty))
                } else {
                    setupRecyclerView(items)
                }
            },
            onError = { e ->
                progressBar.visibility = View.GONE
                showError(getString(R.string.error_generic_with_message, e.message ?: ""))
            }
        )
    }
    
    private fun setupRecyclerView(items: List<CelestialBody>) {
        adapter = ItemRecyclerAdapter(items) { item ->
            openItemDetails(item)
        }
        recyclerView.adapter = adapter
        recyclerView.visibility = View.VISIBLE
        errorTextView.visibility = View.GONE
    }
    
    private fun openItemDetails(item: CelestialBody) {
        val intent = Intent(this, ItemDetailsActivity::class.java).apply {
            putExtra(ItemDetailsActivity.EXTRA_ITEM_ID, item.id)
            putExtra(ItemDetailsActivity.EXTRA_ITEM, item)
        }
        startActivity(intent)
    }
    
    private fun showError(message: String) {
        errorTextView.visibility = View.VISIBLE
        errorTextView.text = message
        recyclerView.visibility = View.GONE
    }
}
