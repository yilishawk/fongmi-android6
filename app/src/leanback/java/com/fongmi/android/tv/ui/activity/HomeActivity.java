package com.fongmi.android.tv.ui.activity;

import android.annotation.SuppressLint;
import android.app.SearchManager;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.FocusHighlight;
import androidx.leanback.widget.HorizontalGridView;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Updater;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.bean.Cache;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Func;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityHomeBinding;
import com.fongmi.android.tv.db.BackupManager;
import com.fongmi.android.tv.event.CastEvent;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.DLNARendererService;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.ui.adapter.BaseDiffCallback;
import com.fongmi.android.tv.ui.adapter.TypeAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.CustomRowPresenter;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.ui.custom.CustomSelector;
import com.fongmi.android.tv.ui.custom.CustomTitleView;
import com.fongmi.android.tv.ui.dialog.SiteDialog;
import com.fongmi.android.tv.ui.presenter.FilterPresenter;
import com.fongmi.android.tv.ui.presenter.FuncPresenter;
import com.fongmi.android.tv.ui.presenter.HeaderPresenter;
import com.fongmi.android.tv.ui.presenter.HistoryPresenter;
import com.fongmi.android.tv.ui.presenter.ProgressPresenter;
import com.fongmi.android.tv.ui.presenter.VodPresenter;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.net.OkHttp;
import com.google.common.collect.Lists;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

public class HomeActivity extends BaseActivity implements CustomTitleView.Listener, VodPresenter.OnClickListener, FuncPresenter.OnClickListener, HistoryPresenter.OnClickListener, TypeAdapter.OnClickListener {

    // 「首页」伪页签的 typeId，与爬虫真实分类区分开。
    private static final String HOME_TAB_ID = "__home__";
    private static final int PENDING_NONE = 0;
    private static final int PENDING_HOME = 1;
    private static final int PENDING_CATEGORY = 2;
    private static final int PENDING_CATEGORY_MORE = 3;

    private ActivityHomeBinding mBinding;
    private ArrayObjectAdapter mHistoryAdapter;
    private ArrayObjectAdapter mFuncAdapter;
    private ArrayObjectAdapter mAdapter;
    private HistoryPresenter mPresenter;
    private SiteViewModel mViewModel;
    private Result mResult;
    private Result mHomeResult;
    private Clock mClock;
    private TypeAdapter mTabAdapter;
    private View mTabOldView;
    private int mCurrentTab;
    private int pendingResult = PENDING_NONE;
    private boolean previewingCategory;
    private List<Object> mHomeRows;
    private String mPreviewTypeId;
    private ArrayObjectAdapter mPreviewLast;
    // 首页内展开的筛选：筛选行插在分类列表顶部（与 TypeFragment 同机制），
    // 页签保留在上方，左移即可回首页，不再跳 VodActivity。
    private boolean filterVisible;
    private List<Filter> mFilters = new ArrayList<>();
    private HashMap<String, String> mExtends = new HashMap<>();
    private final HashMap<String, List<Filter>> mFilterCache = new HashMap<>();
    private final HashMap<String, HashMap<String, String>> mExtendCache = new HashMap<>();
    // 分类预览翻页（借鉴 webhtv-android6）：单 RecyclerView 承载首页行与分类行，
    // 不再用 hide/show 的 FolderFragment——切回已缓存分类时 fragment 视图/焦点
    // 状态不可靠，正是右→左第一分类空列表的来源。
    private final CustomScroller mScroller = new CustomScroller(this::onLoadMore);

    private Site getHome() {
        return VodConfig.get().getHome();
    }

    private Config getConfig() {
        return VodConfig.get().getConfig();
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityHomeBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        checkAction(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        // 合并界面：启动即当前爬虫界面（爬虫名 + 首页/分类页签），不再跳点播界面。
        mResult = Result.empty();
        mHomeResult = Result.empty();
        mClock = Clock.create(mBinding.clock);
        mBinding.progressLayout.showProgress();
        PermissionUtil.requestNotify(this);
        DLNARendererService.start(this);
        Updater.create().start(this);
        setRecyclerView();
        setTabs();
        setViewModel();
        setAdapter();
        initConfig();
        setTitle();
        setLogo();
    }

    @Override
    protected void initEvent() {
        mBinding.title.setListener(this);
        mBinding.recycler.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                if (mCurrentTab == 0 && !previewingCategory) mBinding.toolbar.setVisibility(position == 0 ? View.VISIBLE : View.GONE);
                if (mPresenter.isDelete()) setHistoryDelete(false);
            }
        });
        mBinding.tabs.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                if (child == null) return;
                onTabSelected(child, position);
            }
        });
        mBinding.tabs.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) mBinding.toolbar.setVisibility(mBinding.tabs.getSelectedPosition() <= 0 ? View.VISIBLE : View.GONE);
        });
    }

    // 顶栏页签：首页 + 当前爬虫全部大分类。焦点落到哪个页签就立刻显示哪页，
    // 不需要按确认（与照片里遥控右移即进分类列表一致）。
    private void setTabs() {
        mBinding.tabs.setHorizontalSpacing(ResUtil.dp2px(16));
        mBinding.tabs.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.tabs.setAdapter(mTabAdapter = new TypeAdapter(this));
        buildTabs(Result.empty());
    }

    private Class homeTab() {
        Class item = new Class();
        item.setTypeId(HOME_TAB_ID);
        item.setTypeName("首页");
        return item;
    }

    private boolean isHomeTab(Class item) {
        return item != null && HOME_TAB_ID.equals(item.getTypeId());
    }

    // homeContent 结果到达（启动/切爬虫/刷新）时重建页签并回到首页页。
    private void buildTabs(Result result) {
        filterVisible = false;
        mFilters = new ArrayList<>();
        mExtends = new HashMap<>();
        mFilterCache.clear();
        mExtendCache.clear();
        List<Class> items = new ArrayList<>();
        items.add(homeTab());
        if (result != null) items.addAll(result.getTypes());
        mTabAdapter.addAll(items);
        mCurrentTab = 0;
        mBinding.tabs.setSelectedPosition(0);
        mBinding.toolbar.setVisibility(View.VISIBLE);
    }

    private void onTabSelected(@Nullable RecyclerView.ViewHolder child, int position) {
        if (mTabOldView != null) mTabOldView.setSelected(false);
        if ((mTabOldView = child != null ? child.itemView : null) != null) mTabOldView.setSelected(true);
        mCurrentTab = position;
        mBinding.toolbar.setVisibility(position <= 0 ? View.VISIBLE : View.GONE);
        if (position <= 0) {
            App.removeCallbacks(mCategoryRunnable);
            App.post(mHomeRunnable, 100);
        } else {
            App.removeCallbacks(mHomeRunnable);
            App.post(mCategoryRunnable, 100);
        }
    }

    private final Runnable mHomeRunnable = () -> exitPreview();

    private final Runnable mCategoryRunnable = () -> {
        int position = mBinding.tabs.getSelectedPosition();
        if (position <= 0 || position >= mTabAdapter.getItemCount()) return;
        if (!previewingCategory && pendingResult != PENDING_NONE) return;
        Class type = mTabAdapter.get(position);
        // 焦点从筛选/列表回到已停留的页签时不重载，否则筛选会被关掉、列表闪烁。
        if (previewingCategory && type.getTypeId().equals(mPreviewTypeId)) return;
        loadCategory(type);
    };

    private Class getCurrentType() {
        if (mCurrentTab <= 0 || mCurrentTab >= mTabAdapter.getItemCount()) return null;
        return mTabAdapter.get(mCurrentTab);
    }

    private void clearContentRows() {
        if (mAdapter.size() > 0) mAdapter.removeItems(0, mAdapter.size());
    }

    // 进入分类预览前快照首页行；连续换分类不重新快照。
    private void enterPreview() {
        if (previewingCategory) return;
        mHomeRows = new ArrayList<>();
        for (int i = 0; i < mAdapter.size(); i++) mHomeRows.add(mAdapter.get(i));
        previewingCategory = true;
        mBinding.toolbar.setVisibility(View.GONE);
    }

    // 退出预览：原样恢复首页行快照，零网络。
    private void exitPreview() {
        if (!previewingCategory) return;
        setFilterIcon(mPreviewTypeId, false);
        filterVisible = false;
        previewingCategory = false;
        pendingResult = PENDING_NONE;
        mPreviewTypeId = null;
        mPreviewLast = null;
        mScroller.reset();
        mBinding.toolbar.setVisibility(View.VISIBLE);
        clearContentRows();
        if (mHomeRows != null) {
            mAdapter.addAll(0, mHomeRows);
            mHomeRows = null;
        }
        mBinding.progressLayout.showContent();
        getHistory();
    }

    // 整页重建（切爬虫/刷新）丢弃预览状态。
    private void dropPreview() {
        setFilterIcon(mPreviewTypeId, false);
        filterVisible = false;
        previewingCategory = false;
        mHomeRows = null;
        mPreviewTypeId = null;
        mPreviewLast = null;
        mScroller.reset();
        mBinding.toolbar.setVisibility(View.VISIBLE);
        mBinding.progressLayout.showContent();
    }

    private void loadCategory(Class type) {
        if (type == null || type.getTypeId().isEmpty()) return;
        enterPreview();
        setFilterIcon(mPreviewTypeId, false);
        filterVisible = false;
        clearContentRows();
        mPreviewTypeId = type.getTypeId();
        prepareFilters(type.getTypeId());
        mPreviewLast = null;
        mScroller.reset();
        mBinding.progressLayout.showProgress();
        pendingResult = PENDING_CATEGORY;
        mViewModel.categoryContent(getHome().getKey(), type.getTypeId(), "1", true, new HashMap<>(mExtends));
    }

    // 筛选定义与已选值按分类缓存：切走再回来、关掉再打开都保留选择。
    private void prepareFilters(String typeId) {
        mFilters = mFilterCache.computeIfAbsent(typeId, Cache::copy);
        mExtends = mExtendCache.computeIfAbsent(typeId, id -> {
            HashMap<String, String> extend = new HashMap<>();
            for (Filter filter : mFilters) {
                if (filter.getInit() != null) extend.put(filter.getKey(), filter.setSelected(filter.getInit()));
            }
            return extend;
        });
    }

    private int filterRowCount() {
        return filterVisible ? mFilters.size() : 0;
    }

    // 只清内容行，保留顶部筛选行（筛选切换/刷新时用）。
    private void removeContentRows() {
        int start = filterRowCount();
        if (mAdapter.size() > start) mAdapter.removeItems(start, mAdapter.size() - start);
    }

    private void setFilterIcon(String typeId, boolean visible) {
        if (typeId == null || mTabAdapter == null) return;
        for (int i = 0; i < mTabAdapter.getItemCount(); i++) {
            Class item = mTabAdapter.get(i);
            if (typeId.equals(item.getTypeId())) {
                item.setFilter(visible);
                mTabAdapter.notifyItemChanged(i);
                return;
            }
        }
    }

    private ListRow getFilterRow(Filter filter) {
        FilterPresenter presenter = new FilterPresenter(filter.getKey());
        ArrayObjectAdapter adapter = new ArrayObjectAdapter(presenter);
        presenter.setOnClickListener((key, item) -> onFilterClick(adapter, key, item));
        adapter.setItems(filter.getValue(), null);
        return new ListRow(adapter);
    }

    private void onFilterClick(ArrayObjectAdapter adapter, String key, Value item) {
        for (int i = 0; i < adapter.size(); i++) ((Value) adapter.get(i)).setSelected(item);
        adapter.notifyArrayItemRangeChanged(0, adapter.size());
        if (item.isSelected()) mExtends.put(key, item.getV());
        else mExtends.remove(key);
        reloadCategory();
    }

    // 选筛选/页签上键刷新：保留筛选行，只重拉该分类第一页。
    private void reloadCategory() {
        if (!previewingCategory || mPreviewTypeId == null) return;
        removeContentRows();
        mPreviewLast = null;
        mScroller.reset();
        if (filterVisible) mBinding.progressLayout.showContent();
        else mBinding.progressLayout.showProgress();
        pendingResult = PENDING_CATEGORY;
        mViewModel.categoryContent(getHome().getKey(), mPreviewTypeId, "1", true, new HashMap<>(mExtends));
    }

    private void toggleFilter() {
        toggleFilter(getCurrentType());
    }

    private void toggleFilter(Class type) {
        if (type == null) return;
        if (!previewingCategory || !type.getTypeId().equals(mPreviewTypeId)) loadCategory(type);
        if (mFilters.isEmpty()) return;
        setFilterVisible(!filterVisible);
    }

    private void setFilterVisible(boolean visible) {
        if (filterVisible == visible) return;
        filterVisible = visible;
        setFilterIcon(mPreviewTypeId, visible);
        if (visible) {
            List<ListRow> rows = new ArrayList<>();
            for (Filter filter : mFilters) rows.add(getFilterRow(filter));
            mAdapter.addAll(0, rows);
        } else if (mAdapter.size() >= mFilters.size()) {
            mAdapter.removeItems(0, mFilters.size());
        }
        // 回到列表顶部：页签按 Down 落到第一行筛选（或收起后的第一行内容）。
        mBinding.recycler.setSelectedPosition(0);
        mBinding.recycler.postDelayed(() -> mBinding.recycler.scrollToPosition(0), 48);
    }

    private boolean onLoadMore(String page) {
        if (!previewingCategory || mPreviewTypeId == null || pendingResult != PENDING_NONE) return false;
        pendingResult = PENDING_CATEGORY_MORE;
        mViewModel.categoryContent(getHome().getKey(), mPreviewTypeId, page, true, new HashMap<>(mExtends));
        return true;
    }

    private void endPreviewLoading(Result result) {
        if (!previewingCategory) return;
        mScroller.endLoading(result);
        if (result.getList().isEmpty()) return;
        if (!mScroller.isDisable() && mAdapter.size() - filterRowCount() < 5) mScroller.checkMore();
    }

    private void appendPreviewPage(Result result) {
        Style style = result.getStyle(getHome().getStyle());
        List<Vod> items = result.getList();
        if (style.isList()) {
            mAdapter.addAll(mAdapter.size(), items);
            return;
        }
        if (mPreviewLast != null && !items.isEmpty()) {
            int room = Product.getColumn(style) - mPreviewLast.size();
            if (room > 0) {
                int take = Math.min(room, items.size());
                mPreviewLast.addAll(mPreviewLast.size(), items.subList(0, take));
                items = items.subList(take, items.size());
            }
        }
        if (items.isEmpty()) return;
        mAdapter.addAll(mAdapter.size(), buildGridRows(items, style));
    }

    private List<ListRow> buildGridRows(List<Vod> items, Style style) {
        List<ListRow> rows = new ArrayList<>();
        VodPresenter presenter = new VodPresenter(this, style);
        for (List<Vod> part : Lists.partition(items, Product.getColumn(style))) {
            ArrayObjectAdapter adapter = new ArrayObjectAdapter(presenter);
            adapter.addAll(0, part);
            rows.add(new ListRow(adapter));
        }
        mPreviewLast = rows.isEmpty() ? null : (ArrayObjectAdapter) rows.get(rows.size() - 1).getAdapter();
        return rows;
    }

    private void selectTab(int position) {
        mBinding.tabs.setSelectedPosition(position);
        mCurrentTab = position;
        if (position == 0) exitPreview();
        mBinding.tabs.requestFocus();
    }

    public void closeFilter() {
        if (filterVisible) setFilterVisible(false);
    }

    private void checkAction(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            VideoActivity.push(this, intent.getStringExtra(Intent.EXTRA_TEXT));
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            PermissionUtil.requestFile(this, allGranted -> checkType(intent));
        } else if (Intent.ACTION_SEARCH.equals(intent.getAction())) {
            String keyword = intent.getStringExtra(SearchManager.QUERY);
            if (!TextUtils.isEmpty(keyword)) SearchActivity.start(this, keyword);
        }
    }

    private void checkType(Intent intent) {
        if ("text/plain".equals(intent.getType()) || UrlUtil.path(intent.getData()).endsWith(".m3u")) {
            FileChooser.getUri(intent, uri -> loadLive(UrlUtil.toLocalUrl(uri)));
        } else {
            FileChooser.getUri(intent, uri -> VideoActivity.file(this, uri));
        }
    }

    @SuppressLint("RestrictedApi")
    private void setRecyclerView() {
        CustomSelector selector = new CustomSelector();
        selector.addPresenter(Integer.class, new HeaderPresenter());
        selector.addPresenter(String.class, new ProgressPresenter());
        selector.addPresenter(Vod.class, new VodPresenter(this, Style.list()));
        selector.addPresenter(ListRow.class, new CustomRowPresenter(16), VodPresenter.class);
        selector.addPresenter(ListRow.class, new CustomRowPresenter(16), FuncPresenter.class);
        selector.addPresenter(ListRow.class, new CustomRowPresenter(8, FocusHighlight.ZOOM_FACTOR_NONE, HorizontalGridView.FOCUS_SCROLL_ALIGNED), FilterPresenter.class);
        selector.addPresenter(ListRow.class, new CustomRowPresenter(16, FocusHighlight.ZOOM_FACTOR_SMALL, HorizontalGridView.FOCUS_SCROLL_ALIGNED), HistoryPresenter.class);
        mBinding.recycler.setAdapter(new ItemBridgeAdapter(mAdapter = new ArrayObjectAdapter(selector)));
        mBinding.recycler.setVerticalSpacing(ResUtil.dp2px(16));
        mBinding.recycler.addOnScrollListener(mScroller);
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(this, this::onResult);
    }

    private void onResult(Result result) {
        if (result == null || pendingResult == PENDING_NONE) return;
        if (pendingResult == PENDING_CATEGORY_MORE) {
            pendingResult = PENDING_NONE;
            if (!previewingCategory) return;
            mResult = result;
            appendPreviewPage(result);
            endPreviewLoading(result);
            return;
        }
        boolean category = pendingResult == PENDING_CATEGORY;
        pendingResult = PENDING_NONE;
        if (previewingCategory) removeContentRows();
        else mAdapter.remove("progress");
        if (!category) {
            Cache.clear().put(result);
            buildTabs(mHomeResult = result);
        }
        mResult = result;
        addVideo(result, category);
    }

    private void setAdapter() {
        mHistoryAdapter = new ArrayObjectAdapter(mPresenter = new HistoryPresenter(this));
        mFuncAdapter = new ArrayObjectAdapter(new FuncPresenter(this));
        resetContentRows();
    }

    private void resetContentRows() {
        mAdapter.clear();
        mAdapter.add(new ListRow(mFuncAdapter));
        mAdapter.add(R.string.home_history);
        mAdapter.add(R.string.home_recommend);
    }

    private void setTitle() {
        List<String> items = Arrays.asList(getHome().getName(), getConfig().getName(), getString(R.string.app_name));
        Optional<String> optional = items.stream().filter(s -> !TextUtils.isEmpty(s)).findFirst();
        optional.ifPresent(s -> mBinding.title.setText(s));
    }

    private void initConfig() {
        VodConfig.get().init().load(getCallback());
        LiveConfig.get().init().load();
        WallConfig.get().init();
    }

    private Callback getCallback() {
        return new Callback() {
            @Override
            public void success() {
                showContent();
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
                showContent();
            }
        };
    }

    private void showContent() {
        mBinding.progressLayout.showContent();
        checkAction(getIntent());
        setFocus();
    }

    private void loadLive(String url) {
        if (isFinishing() || isDestroyed()) return;
        LiveConfig.load(Config.find(url, 1), new Callback() {
            @Override
            public void success() {
                LiveActivity.start(getActivity());
            }
        });
    }

    private void setFocus() {
        mBinding.title.setSelected(true);
        App.post(() -> mBinding.title.setFocusable(true), 500);
        if (!mBinding.title.hasFocus()) mBinding.tabs.requestFocus();
    }

    private void getVideo() {
        mResult = Result.empty();
        mHomeResult = Result.empty();
        dropPreview();
        resetContentRows();
        getHistory();
        mBinding.tabs.setSelectedPosition(0);
        mCurrentTab = 0;
        mAdapter.add("progress");
        pendingResult = PENDING_HOME;
        mViewModel.homeContent();
    }

    private void addVideo(Result result, boolean category) {
        Style style = result.getStyle(getHome().getStyle());
        List<Object> rows = new ArrayList<>();
        if (style.isList()) rows.addAll(result.getList());
        else rows.addAll(buildGridRows(result.getList(), style));
        if (!previewingCategory) {
            mAdapter.addAll(mAdapter.size(), rows);
            return;
        }
        mAdapter.addAll(filterRowCount(), rows);
        // 筛选展开时结果为空也要留住筛选行，不能切到空状态把筛选盖掉。
        if (rows.isEmpty() && !filterVisible) mBinding.progressLayout.showEmpty();
        else mBinding.progressLayout.showContent();
        endPreviewLoading(result);
    }

    private void setFunc() {
        List<Func> items = new ArrayList<>();
        if (LiveConfig.hasUrl()) items.add(Func.create(R.string.home_live));
        items.add(Func.create(R.string.home_search));
        items.add(Func.create(R.string.home_keep));
        items.add(Func.create(R.string.home_push));
        items.add(Func.create(R.string.home_setting));
        mFuncAdapter.setItems(items, new BaseDiffCallback<Func>());
    }

    private void getHistory() {
        getHistory(false);
    }

    private void getHistory(boolean renew) {
        if (previewingCategory) return;
        List<History> items = History.get();
        int historyIndex = getHistoryIndex();
        int recommendIndex = getRecommendIndex();
        boolean exist = recommendIndex - historyIndex == 2;
        if (renew) mHistoryAdapter = new ArrayObjectAdapter(mPresenter = new HistoryPresenter(this));
        if ((items.isEmpty() && exist) || (renew && exist)) mAdapter.removeItems(historyIndex, 1);
        if ((!items.isEmpty() && !exist) || (renew && exist)) mAdapter.add(historyIndex, new ListRow(mHistoryAdapter));
        mHistoryAdapter.setItems(items, new BaseDiffCallback<History>());
    }

    private void setHistoryDelete(boolean delete) {
        mPresenter.setDelete(delete);
        mHistoryAdapter.notifyArrayItemRangeChanged(0, mHistoryAdapter.size());
    }

    private void clearHistory() {
        mAdapter.removeItems(getHistoryIndex(), 1);
        History.clear(VodConfig.getCid());
        mPresenter.setDelete(false);
        mHistoryAdapter.clear();
    }

    private int getHistoryIndex() {
        return mAdapter.indexOf(R.string.home_history) + 1;
    }

    private int getRecommendIndex() {
        return mAdapter.indexOf(R.string.home_recommend) + 1;
    }

    private void setLogo() {
        ImgUtil.logo(mBinding.logo);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onConfigEvent(ConfigEvent event) {
        switch (event.type()) {
            case VOD:
                RefreshEvent.history();
                RefreshEvent.home();
                setLogo();
                break;
            case COMMON:
                setFunc();
                break;
            case BOOT:
                LiveActivity.start(this);
                break;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        switch (event.getType()) {
            case HOME:
                getVideo();
                setTitle();
                break;
            case HISTORY:
                getHistory();
                break;
            case SIZE:
                getVideo();
                getHistory(true);
                break;
            case CATEGORY:
                if (previewingCategory) reloadCategory();
                break;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onServerEvent(ServerEvent event) {
        switch (event.type()) {
            case SEARCH:
                SearchActivity.start(this, event.text());
                break;
            case PUSH:
                VideoActivity.push(this, event.text());
                break;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onCastEvent(CastEvent event) {
        if (VodConfig.get().getConfig().equals(event.config())) {
            VideoActivity.cast(this, event.history());
        } else {
            VodConfig.load(event.config(), getCallback(event));
        }
    }

    private Callback getCallback(CastEvent event) {
        return new Callback() {
            @Override
            public void success() {
                onCastEvent(event);
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
            }
        };
    }

    @Override
    public void onItemClick(Func item) {
        if (item.getResId() == R.string.home_vod) selectTab(mTabAdapter.getItemCount() > 1 ? 1 : 0);
        else if (item.getResId() == R.string.home_live) LiveActivity.start(this);
        else if (item.getResId() == R.string.home_keep) KeepActivity.start(this);
        else if (item.getResId() == R.string.home_push) PushActivity.start(this);
        else if (item.getResId() == R.string.home_search) SearchActivity.start(this);
        else if (item.getResId() == R.string.home_setting) SettingActivity.start(this);
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isAction()) mViewModel.action(getHome().getKey(), item.getAction());
        else if (getHome().isIndex()) CollectActivity.start(this, item.getName());
        else VideoActivity.start(this, getHome().getKey(), item.getId(), item.getName(), item.getPic());
    }

    @Override
    public boolean onLongClick(Vod item) {
        if (item.isAction()) return false;
        CollectActivity.start(this, item.getName());
        return true;
    }

    @Override
    public void onItemClick(History item) {
        VideoActivity.start(this, item.getSiteKey(), item.getVodId(), item.getVodName(), item.getVodPic());
    }

    @Override
    public void onItemDelete(History item) {
        mHistoryAdapter.remove(item.delete());
        if (mHistoryAdapter.size() > 0) return;
        mAdapter.removeItems(getHistoryIndex(), 1);
        mPresenter.setDelete(false);
    }

    @Override
    public boolean onLongClick() {
        if (mPresenter.isDelete()) clearHistory();
        else setHistoryDelete(true);
        return true;
    }

    @Override
    public void showDialog() {
        // 取消待执行的页签切换；SiteDialog 走 webhtv 的直弹+壳先行路径。
        App.removeCallbacks(mHomeRunnable);
        App.removeCallbacks(mCategoryRunnable);
        SiteDialog.create().show(this);
    }

    @Override
    public void onRefresh() {
        getVideo();
    }

    @Override
    public void setSite(Site item) {
        VodConfig.get().setHome(item);
    }

    // 页签点击：首页唤起爬虫列表；分类页签在首页内展开/收起筛选，
    // 页签保留，左移即可回首页，不再跳完整分类页。
    @Override
    public void onItemClick(Class item) {
        if (isHomeTab(item)) showDialog();
        else toggleFilter(item);
    }

    @Override
    public void onRefresh(Class item) {
        if (isHomeTab(item)) getVideo();
        else if (previewingCategory && item.getTypeId().equals(mPreviewTypeId)) reloadCategory();
        else loadCategory(item);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (KeyUtil.isMenuKey(event)) {
            Class type = getCurrentType();
            if (type != null) {
                boolean closing = filterVisible;
                toggleFilter();
                // 焦点在筛选行里时收起筛选，焦点回页签，避免落到被移除的行。
                if (closing) mBinding.tabs.requestFocus();
            } else showDialog();
        }
        if (KeyUtil.isActionDown(event) && KeyUtil.isDownKey(event) && getCurrentFocus() == mBinding.title) return mBinding.tabs.requestFocus();
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        mClock.start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        mClock.stop();
    }

    @Override
    protected void onBackInvoked() {
        if (filterVisible) {
            setFilterVisible(false);
            mBinding.tabs.requestFocus();
        } else if (previewingCategory) {
            if (mBinding.recycler.getSelectedPosition() != 0) mBinding.recycler.scrollToPosition(0);
            else selectTab(0);
        } else if (mBinding.progressLayout.isProgress()) {
            showContent();
        } else if (mPresenter.isDelete()) {
            setHistoryDelete(false);
        } else if (mBinding.recycler.getSelectedPosition() != 0) {
            mBinding.recycler.scrollToPosition(0);
        } else {
            if (PlaybackService.isRunning()) Util.moveToBackground(this);
            else super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        DLNARendererService.stop(this);
        LiveConfig.get().clear();
        VodConfig.get().clear();
        BackupManager.backup();
        OkHttp.get().clear();
        Source.get().exit();
        Server.get().stop();
        super.onDestroy();
    }
}
