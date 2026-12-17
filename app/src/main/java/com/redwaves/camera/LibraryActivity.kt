package com.redwaves.camera

import android.app.Dialog
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.redwaves.camera.databinding.ActivityLibraryBinding

class LibraryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLibraryBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        val photos = loadRedwavesPhotos()
        if (photos.isEmpty()) {
            binding.tvEmpty.visibility = View.VISIBLE
            binding.recyclerPhotos.visibility = View.GONE
        } else {
            binding.recyclerPhotos.layoutManager = GridLayoutManager(this, 3)
            binding.recyclerPhotos.adapter = PhotoAdapter(photos) { uri ->
                showFullScreenPhoto(uri)
            }
        }
    }

    private fun loadRedwavesPhotos(): List<Uri> {
        val uris = mutableListOf<Uri>()
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Images.Media._ID)

        val (selection, selectionArgs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?" to arrayOf("%Redwaves%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Images.Media.DATA} LIKE ?" to arrayOf("%/Pictures/Redwaves/%")
        }

        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    uris.add(ContentUris.withAppendedId(collection, id))
                }
            }
        } catch (_: SecurityException) {
            // Storage permission not granted; return empty list safely
        }
        return uris
    }

    private fun showFullScreenPhoto(uri: Uri) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val imageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF000000.toInt())
            setOnClickListener { dialog.dismiss() }
        }
        Glide.with(this).load(uri).into(imageView)
        dialog.setContentView(imageView)
        dialog.show()
    }

    private class PhotoAdapter(
        private val items: List<Uri>,
        private val onClick: (Uri) -> Unit
    ) : RecyclerView.Adapter<PhotoAdapter.PhotoVH>() {

        class PhotoVH(val imageView: ImageView) : RecyclerView.ViewHolder(imageView)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoVH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_photo, parent, false) as ImageView
            return PhotoVH(view)
        }

        override fun onBindViewHolder(holder: PhotoVH, position: Int) {
            val uri = items[position]
            Glide.with(holder.imageView).load(uri).into(holder.imageView)
            holder.imageView.setOnClickListener { onClick(uri) }
        }

        override fun getItemCount() = items.size
    }
}
