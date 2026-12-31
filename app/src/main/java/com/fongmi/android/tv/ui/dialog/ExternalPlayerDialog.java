package com.fongmi.android.tv.ui.dialog;

import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogExternalPlayerBinding;
import com.fongmi.android.tv.playback.PlaybackIntent;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// In-app external player picker. The system chooser does not take D-pad focus
// on some Android 6 TVs, so list the players here where the remote works and
// launch the chosen one (e.g. mpv-android) directly.
public final class ExternalPlayerDialog extends BaseBottomSheetDialog {

    private DialogExternalPlayerBinding binding;
    private String url;
    private Map<String, String> headers;
    private boolean isVod;
    private long position;
    private CharSequence title;

    public static void show(FragmentActivity activity, String url, Map<String, String> headers, boolean isVod, long position, CharSequence title) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) if (fragment instanceof ExternalPlayerDialog) return;
        if (PlaybackIntent.queryExternalPlayers(url).isEmpty()) {
            Notify.show(R.string.error_empty);
            return;
        }
        ExternalPlayerDialog dialog = new ExternalPlayerDialog();
        dialog.url = url;
        dialog.headers = headers == null ? null : new HashMap<>(headers);
        dialog.isVod = isVod;
        dialog.position = position;
        dialog.title = title;
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogExternalPlayerBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        PackageManager pm = requireActivity().getPackageManager();
        List<ResolveInfo> players = PlaybackIntent.queryExternalPlayers(url);
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (ResolveInfo info : players) {
            TextView item = (TextView) inflater.inflate(R.layout.adapter_external_player, binding.container, false);
            item.setText(info.loadLabel(pm));
            Drawable icon = info.loadIcon(pm);
            int size = ResUtil.dp2px(32);
            icon.setBounds(0, 0, size, size);
            item.setCompoundDrawables(icon, null, null, null);
            item.setOnClickListener(view -> select(info));
            binding.container.addView(item);
        }
        if (binding.container.getChildCount() > 0) binding.container.getChildAt(0).requestFocus();
    }

    private void select(ResolveInfo info) {
        FragmentActivity activity = getActivity();
        if (activity instanceof PlaybackActivity owner) owner.onExternalPlayer(info, url, headers, isVod, position, title);
        dismiss();
    }
}
