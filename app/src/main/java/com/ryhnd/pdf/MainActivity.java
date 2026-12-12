package com.ryhnd.pdf;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int PICK_PHOTOS = 1;
    private static final int SAVE_PDF = 2;
    /** Sisi terpanjang foto di dalam PDF: cukup tajam, ukuran file tetap kecil. */
    private static final int MAX_SIDE = 2000;

    private final ArrayList<Uri> photos = new ArrayList<>();
    private Uri lastPdf;
    private boolean busy;

    private TextView status;
    private Button pick;
    private Button make;
    private Button share;
    private Button clear;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        pick = findViewById(R.id.pick);
        make = findViewById(R.id.make);
        share = findViewById(R.id.share);
        clear = findViewById(R.id.clear);

        pick.setOnClickListener(v -> pickPhotos());
        make.setOnClickListener(v -> chooseSaveLocation());
        share.setOnClickListener(v -> sharePdf());
        clear.setOnClickListener(v -> {
            photos.clear();
            lastPdf = null;
            refresh();
        });

        if (state != null) {
            ArrayList<Uri> saved = state.getParcelableArrayList("photos");
            if (saved != null) {
                photos.addAll(saved);
            }
            lastPdf = state.getParcelable("lastPdf");
        }
        refresh();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelableArrayList("photos", photos);
        state.putParcelable("lastPdf", lastPdf);
    }

    private void refresh() {
        if (busy) {
            status.setText("Lagi bikin PDF...");
        } else if (lastPdf != null) {
            status.setText("PDF tersimpan (" + photos.size() + " halaman).");
        } else if (photos.isEmpty()) {
            status.setText("Belum ada foto.");
        } else {
            status.setText(photos.size() + " foto dipilih.");
        }
        pick.setEnabled(!busy);
        make.setEnabled(!busy && !photos.isEmpty());
        share.setEnabled(!busy && lastPdf != null);
        clear.setEnabled(!busy && !photos.isEmpty());
    }

    private void pickPhotos() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_PHOTOS);
    }

    private void chooseSaveLocation() {
        String time = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        intent.putExtra(Intent.EXTRA_TITLE, "Foto-" + time + ".pdf");
        startActivityForResult(intent, SAVE_PDF);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) {
            return;
        }
        if (request == PICK_PHOTOS) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    photos.add(clip.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                photos.add(data.getData());
            }
            lastPdf = null;
            refresh();
        } else if (request == SAVE_PDF && data.getData() != null) {
            writePdf(data.getData());
        }
    }

    private void writePdf(Uri target) {
        List<Uri> input = new ArrayList<>(photos);
        busy = true;
        lastPdf = null;
        refresh();

        new Thread(() -> {
            String error = null;
            try (OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
                JpegPdf pdf = new JpegPdf(out);
                for (Uri photo : input) {
                    addPage(pdf, photo);
                }
                pdf.finish();
            } catch (Exception | OutOfMemoryError e) {
                error = String.valueOf(e.getMessage());
                deleteQuietly(target);
            }

            String failure = error;
            runOnUiThread(() -> {
                busy = false;
                if (failure == null) {
                    lastPdf = target;
                    refresh();
                    Toast.makeText(this, "PDF tersimpan", Toast.LENGTH_SHORT).show();
                } else {
                    refresh();
                    status.setText("Gagal bikin PDF: " + failure);
                }
            });
        }).start();
    }

    private void addPage(JpegPdf pdf, Uri photo) throws IOException {
        // ImageDecoder otomatis mengikuti rotasi EXIF, jadi foto tidak miring.
        ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), photo);
        Bitmap bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            int longest = Math.max(width, height);
            if (longest > MAX_SIDE) {
                decoder.setTargetSize(
                        Math.max(1, width * MAX_SIDE / longest),
                        Math.max(1, height * MAX_SIDE / longest));
            }
        });

        // JPEG tidak punya transparansi, jadi gambar transparan diberi alas putih.
        if (bitmap.hasAlpha()) {
            Bitmap flat = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(),
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(flat);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(bitmap, 0, 0, null);
            bitmap.recycle();
            bitmap = flat;
        }

        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, jpeg);
        pdf.addPage(jpeg.toByteArray(), bitmap.getWidth(), bitmap.getHeight());
        bitmap.recycle();
    }

    private void deleteQuietly(Uri document) {
        try {
            DocumentsContract.deleteDocument(getContentResolver(), document);
        } catch (Exception ignored) {
            // Kalau file setengah jadi tidak bisa dihapus, pesan gagal tetap ditampilkan.
        }
    }

    private void sharePdf() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/pdf");
        send.putExtra(Intent.EXTRA_STREAM, lastPdf);
        send.setClipData(ClipData.newRawUri("PDF", lastPdf));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Bagikan PDF"));
    }
}
