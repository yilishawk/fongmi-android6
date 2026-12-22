package com.fongmi.android.tv.ui.dialog;

import android.view.View;
import android.widget.ImageView;

import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogOsdSettingBinding;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 屏显设置：标题/分辨率/时间/进度/网速五项常驻 OSD 的显隐开关。
 * 背景与文字色全部取主题（MaterialAlertDialogBuilder + ?attr/colorOnSurface），不写死白色。
 * 点击行立即落盘，返回播放页即生效（VideoActivity 每次显隐控制层时重读开关）。
 */
public class OsdSettingDialog extends BaseAlertDialog {

    private DialogOsdSettingBinding binding;

    public static void show(Fragment fragment) {
        new OsdSettingDialog().show(fragment.getChildFragmentManager(), null);
    }

    public static void show(FragmentActivity activity) {
        new OsdSettingDialog().show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogOsdSettingBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setTitle(R.string.player_osd).setView(getBinding().getRoot()).setPositiveButton(R.string.dialog_positive, null);
    }

    @Override
    protected void initView() {
        setIcon(binding.titleIcon, PlayerSetting.isOsdTitle());
        setIcon(binding.sizeIcon, PlayerSetting.isOsdSize());
        setIcon(binding.clockIcon, PlayerSetting.isOsdClock());
        setIcon(binding.progressIcon, PlayerSetting.isOsdProgress());
        setIcon(binding.speedIcon, PlayerSetting.isOsdSpeed());
    }

    @Override
    protected void initEvent() {
        binding.title.setOnClickListener(view -> {
            PlayerSetting.putOsdTitle(!PlayerSetting.isOsdTitle());
            setIcon(binding.titleIcon, PlayerSetting.isOsdTitle());
        });
        binding.size.setOnClickListener(view -> {
            PlayerSetting.putOsdSize(!PlayerSetting.isOsdSize());
            setIcon(binding.sizeIcon, PlayerSetting.isOsdSize());
        });
        binding.clock.setOnClickListener(view -> {
            PlayerSetting.putOsdClock(!PlayerSetting.isOsdClock());
            setIcon(binding.clockIcon, PlayerSetting.isOsdClock());
        });
        binding.progress.setOnClickListener(view -> {
            PlayerSetting.putOsdProgress(!PlayerSetting.isOsdProgress());
            setIcon(binding.progressIcon, PlayerSetting.isOsdProgress());
        });
        binding.speed.setOnClickListener(view -> {
            PlayerSetting.putOsdSpeed(!PlayerSetting.isOsdSpeed());
            setIcon(binding.speedIcon, PlayerSetting.isOsdSpeed());
        });
    }

    private void setIcon(ImageView icon, boolean visible) {
        icon.setImageResource(visible ? R.drawable.ic_osd_eye : R.drawable.ic_osd_eye_off);
    }
}
