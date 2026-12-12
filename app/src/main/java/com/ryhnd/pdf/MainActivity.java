package com.ryhnd.pdf;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int PICK_DOCUMENT = 1;
    private static final int PICK_PHOTOS = 2;
    private static final int SAVE_PDF = 3;
    /** Sisi terpanjang foto di dalam PDF: cukup tajam, ukuran file tetap kecil. */
    private static final int MAX_SIDE = 2000;
    private static final float PAGE_WIDTH = 595.3f;
    private static final String DOCX_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private final ArrayList<Uri> photos = new ArrayList<>();
    private Uri document;
    private String documentName;
    private Uri lastPdf;
    private String lastMessage;
    private boolean busy;

    private TextView status;
    private Button pickDocument;
    private Button pickPhotos;
    private Button make;
    private Button open;
    private Button share;
    private Button clear;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        pickDocument = findViewById(R.id.pickDocument);
        pickPhotos = findViewById(R.id.pickPhotos);
        make = findViewById(R.id.make);
        open = findViewById(R.id.open);
        share = findViewById(R.id.share);
        clear = findViewById(R.id.clear);

        pickDocument.setOnClickListener(v -> pickDocument());
        pickPhotos.setOnClickListener(v -> pickPhotos());
        make.setOnClickListener(v -> chooseSaveLocation());
        open.setOnClickListener(v -> openPdf());
        share.setOnClickListener(v -> sharePdf());
        clear.setOnClickListener(v -> {
            document = null;
            photos.clear();
            lastPdf = null;
            refresh();
        });

        if (state != null) {
            ArrayList<Uri> saved = state.getParcelableArrayList("photos");
            if (saved != null) {
                photos.addAll(saved);
            }
            document = state.getParcelable("document");
            documentName = state.getString("documentName");
            lastPdf = state.getParcelable("lastPdf");
            lastMessage = state.getString("lastMessage");
        }
        refresh();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelableArrayList("photos", photos);
        state.putParcelable("document", document);
        state.putString("documentName", documentName);
        state.putParcelable("lastPdf", lastPdf);
        state.putString("lastMessage", lastMessage);
    }

    private boolean hasInput() {
        return document != null || !photos.isEmpty();
    }

    private void refresh() {
        if (busy) {
            status.setText("Lagi ngerapihin...");
        } else if (lastPdf != null) {
            status.setText(lastMessage);
        } else if (document != null) {
            status.setText(documentName);
        } else if (!photos.isEmpty()) {
            status.setText(photos.size() + " foto dipilih.");
        } else {
            status.setText("Belum ada file.");
        }
        pickDocument.setEnabled(!busy);
        pickPhotos.setEnabled(!busy);
        make.setEnabled(!busy && hasInput());
        open.setEnabled(!busy && lastPdf != null);
        share.setEnabled(!busy && lastPdf != null);
        clear.setEnabled(!busy && hasInput());
    }

    private void pickDocument() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        // Sebagian pengelola file menandai DOCX sebagai file biasa.
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {DOCX_TYPE, "application/octet-stream"});
        startActivityForResult(intent, PICK_DOCUMENT);
    }

    private void pickPhotos() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_PHOTOS);
    }

    private void chooseSaveLocation() {
        String name = document != null
                ? documentName.replaceAll("(?i)\\.docx$", "")
                : "Foto-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        intent.putExtra(Intent.EXTRA_TITLE, name + ".pdf");
        startActivityForResult(intent, SAVE_PDF);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) {
            return;
        }
        if (request == PICK_DOCUMENT && data.getData() != null) {
            document = data.getData();
            documentName = displayName(document);
            photos.clear();
            lastPdf = null;
            refresh();
        } else if (request == PICK_PHOTOS) {
            document = null;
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

    private String displayName(Uri uri) {
        String[] columns = {OpenableColumns.DISPLAY_NAME};
        try (Cursor cursor = getContentResolver().query(uri, columns, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                return cursor.getString(0);
            }
        } catch (Exception ignored) {
            // Nama file cuma dipakai untuk tampilan; pakai nama cadangan.
        }
        return "Dokumen.docx";
    }

    private void writePdf(Uri target) {
        Uri source = document;
        List<Uri> input = new ArrayList<>(photos);
        busy = true;
        lastPdf = null;
        refresh();

        new Thread(() -> {
            String message = null;
            String error = null;
            try (OutputStream raw = getContentResolver().openOutputStream(target, "wt");
                    OutputStream out = new BufferedOutputStream(raw, 65536)) {
                message = source != null ? convertDocument(source, out) : convertPhotos(input, out);
            } catch (Exception | OutOfMemoryError e) {
                error = e instanceof OutOfMemoryError ? "memori HP tidak cukup" : String.valueOf(e.getMessage());
                deleteQuietly(target);
            }

            String done = message;
            String failure = error;
            runOnUiThread(() -> {
                busy = false;
                if (failure == null) {
                    lastPdf = target;
                    lastMessage = done;
                    refresh();
                    Toast.makeText(this, "PDF tersimpan", Toast.LENGTH_SHORT).show();
                } else {
                    refresh();
                    status.setText("Gagal bikin PDF: " + failure);
                }
            });
        }).start();
    }

    private String convertDocument(Uri source, OutputStream out) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(source)) {
            Converter.Report report = Converter.convert(in, out, this::loadFont, MainActivity::toJpeg,
                    step -> runOnUiThread(() -> status.setText(step)));
            String message = "PDF jadi: " + report.pages + " halaman, "
                    + report.fullImages + " gambar full.";
            if (report.missingCharacters > 0) {
                message += "\n" + report.missingCharacters + " karakter tidak ada di font (jadi \"?\").";
            }
            if (report.skippedImages > 0) {
                message += "\n" + report.skippedImages + " gambar tidak bisa dibaca.";
            }
            return message;
        }
    }

    private String convertPhotos(List<Uri> input, OutputStream out) throws IOException {
        PdfWriter pdf = new PdfWriter(out);
        for (Uri photo : input) {
            Picture picture = Picture.read(photoToJpeg(photo));
            Converter.fullPage(pdf, pdf.image(picture), picture, PAGE_WIDTH, 0, 0, 0, 0);
        }
        pdf.finish();
        return "PDF jadi: " + input.size() + " halaman.";
    }

    private byte[] loadFont(String file) throws IOException {
        try (InputStream in = getAssets().open("fonts/" + file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            for (int read = in.read(buffer); read > 0; read = in.read(buffer)) {
                bytes.write(buffer, 0, read);
            }
            return bytes.toByteArray();
        }
    }

    private byte[] photoToJpeg(Uri photo) throws IOException {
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
        return compress(bitmap);
    }

    /** Untuk gambar di DOCX yang tidak bisa ditempel langsung ke PDF. */
    private static byte[] toJpeg(byte[] original) {
        Bitmap bitmap = BitmapFactory.decodeByteArray(original, 0, original.length);
        return bitmap == null ? null : compress(bitmap);
    }

    private static byte[] compress(Bitmap bitmap) {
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
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpeg);
        bitmap.recycle();
        return jpeg.toByteArray();
    }

    private void deleteQuietly(Uri file) {
        try {
            DocumentsContract.deleteDocument(getContentResolver(), file);
        } catch (Exception ignored) {
            // Kalau file setengah jadi tidak bisa dihapus, pesan gagal tetap ditampilkan.
        }
    }

    private void openPdf() {
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(lastPdf, "application/pdf");
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Belum ada aplikasi pembuka PDF", Toast.LENGTH_LONG).show();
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
