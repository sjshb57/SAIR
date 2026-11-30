package com.aefyr.sai.ui.dialogs;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import com.aefyr.sai.R;
import com.aefyr.sai.signing.SigningKey;
import com.aefyr.sai.signing.SigningKeyManager;
import com.aefyr.sai.ui.dialogs.base.BaseBottomSheetDialogFragment;
import com.aefyr.sai.utils.Utils;
import com.google.android.material.textfield.TextInputEditText;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SigningKeyDialogFragment extends BaseBottomSheetDialogFragment {
    private static final String TAG = "SigningKeyDialog";
    public interface OnSigningKeyChangedListener {
        void onSigningKeyChanged();
    }

    /** RSA-2048 generation and keystore parsing are slow enough to stutter the UI thread. */
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private TextView mFingerprint;
    private TextInputEditText mPassword;
    private View mContent;
    private ActivityResultLauncher<String[]> mPickFiles;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPickFiles = registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris == null || uris.isEmpty() || mPassword == null)
                return;
            if (uris.size() > 2) {
                showError(new IllegalArgumentException("Select either a keystore, or a key and a certificate"));
                return;
            }
            ContentResolver resolver = requireContext().getContentResolver();
            char[] password = password();
            runInBackground(() -> {
                List<byte[]> files = new ArrayList<>(uris.size());
                try {
                    for (Uri uri : uris)
                        files.add(read(resolver, uri));
                    SigningKeyManager.getInstance().importFrom(files, password);
                } finally {
                    Arrays.fill(password, '\0');
                    for (byte[] file : files)
                        Arrays.fill(file, (byte) 0);
                }
            });
        });
    }

    @Nullable
    @Override
    protected View onCreateContentView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.dialog_signing_key, container, false);
    }

    @Override
    protected void onContentViewCreated(View view, @Nullable Bundle savedInstanceState) {
        super.onContentViewCreated(view, savedInstanceState);
        setTitle(R.string.settings_main_signing_key);
        mContent = view;
        mFingerprint = view.findViewById(R.id.tv_signing_key_fingerprint);
        mPassword = view.findViewById(R.id.et_signing_key_password);
        updateFingerprint();
        view.findViewById(R.id.button_signing_key_import).setOnClickListener(v -> mPickFiles.launch(new String[]{"*/*"}));
        view.findViewById(R.id.button_signing_key_regenerate).setOnClickListener(v -> runInBackground(() -> SigningKeyManager.getInstance().generate()));
        getPositiveButton().setVisibility(View.GONE);
        getNegativeButton().setOnClickListener(v -> dismiss());
        revealBottomSheet();
    }

    private interface KeyOperation {
        void run() throws Exception;
    }

    private void runInBackground(KeyOperation operation) {
        setBusy(true);
        mExecutor.execute(() -> {
            Exception error = null;
            try {
                operation.run();
            } catch (Exception e) {
                error = e;
            }
            final Exception finalError = error;
            mHandler.post(() -> {
                if (!isAdded() || mContent == null)
                    return;
                setBusy(false);
                if (finalError != null) {
                    showError(finalError);
                    return;
                }
                Toast.makeText(requireContext(), R.string.signing_key_updated, Toast.LENGTH_SHORT).show();
                updateFingerprint();
                notifyChanged();
            });
        });
    }

    private void setBusy(boolean busy) {
        if (mContent == null)
            return;
        mContent.findViewById(R.id.button_signing_key_import).setEnabled(!busy);
        mContent.findViewById(R.id.button_signing_key_regenerate).setEnabled(!busy);
    }

    private char[] password() {
        CharSequence typed = mPassword.getText();
        return (typed == null ? "" : typed.toString()).toCharArray();
    }

    private static byte[] read(ContentResolver resolver, Uri uri) throws Exception {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null)
                throw new IllegalStateException("Unable to open the selected file");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > SigningKeyManager.MAX_KEY_FILE_SIZE)
                    throw new IllegalArgumentException("Signing key file is too large");
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private void updateFingerprint() {
        try {
            SigningKey key = SigningKeyManager.getInstance().get();
            mFingerprint.setText(key != null ? key.certificateSha256() : getString(R.string.signing_key_none));
        } catch (Exception e) {
            showError(e);
        }
    }

    private void notifyChanged() {
        OnSigningKeyChangedListener listener = Utils.getParentAs(this, OnSigningKeyChangedListener.class);
        if (listener != null)
            listener.onSigningKeyChanged();
    }

    private void showError(Exception e) {
        Log.w(TAG, "Signing key operation failed", e);
        String message = e.getLocalizedMessage();
        if (TextUtils.isEmpty(message))
            message = e.getClass().getSimpleName();
        if (mFingerprint != null)
            mFingerprint.setText(getString(R.string.signing_key_error, message));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mContent = null;
        mFingerprint = null;
        mPassword = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mExecutor.shutdownNow();
    }
}
