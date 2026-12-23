"""
PhoneMic Win11 Fluent Design 现代主题系统（零第三方依赖，Apache 2.0 友好）。

特性：
- 自动检测 Windows 10/11 系统亮/暗模式，支持 "system" / "light" / "dark" 切换
- 通过 Windows DWM API 启用原生深浅色标题栏、标题栏同色融合与 Win11 圆角
- 为 PySide6 全套控件（主窗口、菜单、卡片、输入框、表格、滑块、滚动条）提供统一现代视觉
"""

from __future__ import annotations

import ctypes
import sys
from typing import Dict

from PySide6.QtCore import QEvent, QObject
from PySide6.QtGui import QColor, QFont, QPalette
from PySide6.QtWidgets import QApplication, QWidget


def detect_windows_dark_mode() -> bool:
    """读取 Windows 注册表判断系统应用是否处于深色模式。非 Windows 返回 False。"""
    if sys.platform != "win32":
        return False
    try:
        import winreg
        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
        ) as key:
            val, _ = winreg.QueryValueEx(key, "AppsUseLightTheme")
            return int(val) == 0
    except Exception:
        return False


def resolve_is_dark(theme_mode: str = "system") -> bool:
    """将 'system' | 'light' | 'dark' 解析为布尔值。"""
    if theme_mode == "dark":
        return True
    if theme_mode == "light":
        return False
    return detect_windows_dark_mode()


DARK_TOKENS: Dict[str, str] = {
    "bg": "#0B1120",
    "surface": "#111A2E",
    "card": "#162033",
    "card_hover": "#1E293B",
    "input_bg": "#0F172A",
    "border": "#243247",
    "border_strong": "#334155",
    "text": "#F1F5F9",
    "text_muted": "#94A3B8",
    "accent": "#38BDF8",
    "accent_hover": "#0EA5E9",
    "accent_pressed": "#0284C7",
    "accent_fg": "#042030",
    "accent_soft": "rgba(56, 189, 248, 0.14)",
    "success": "#10B981",
    "success_soft": "rgba(16, 185, 129, 0.14)",
    "danger": "#FB7185",
    "danger_bg": "#E11D48",
    "danger_hover": "#BE123C",
    "danger_soft": "rgba(251, 113, 133, 0.14)",
    "caption_hex": "0x0020110B",  # COLORREF BGR for #0B1120
}

LIGHT_TOKENS: Dict[str, str] = {
    "bg": "#F3F6FA",
    "surface": "#FFFFFF",
    "card": "#FFFFFF",
    "card_hover": "#F1F5F9",
    "input_bg": "#F8FAFC",
    "border": "#E2E8F0",
    "border_strong": "#CBD5E1",
    "text": "#0F172A",
    "text_muted": "#64748B",
    "accent": "#0284C7",
    "accent_hover": "#0369A1",
    "accent_pressed": "#075985",
    "accent_fg": "#FFFFFF",
    "accent_soft": "rgba(2, 132, 199, 0.10)",
    "success": "#059669",
    "success_soft": "rgba(5, 150, 105, 0.10)",
    "danger": "#E11D48",
    "danger_bg": "#E11D48",
    "danger_hover": "#BE123C",
    "danger_soft": "rgba(225, 29, 72, 0.10)",
    "caption_hex": "0x00FAF6F3",  # COLORREF BGR for #F3F6FA
}


def get_tokens(is_dark: bool) -> Dict[str, str]:
    return DARK_TOKENS if is_dark else LIGHT_TOKENS


def apply_window_chrome(widget: QWidget, is_dark: bool) -> None:
    """在 Windows 10/11 上应用原生 DWM 深浅色标题栏、圆角与同色标题栏融合。"""
    if sys.platform != "win32":
        return
    try:
        hwnd = int(widget.winId())
        if not hwnd:
            return
        dwmapi = ctypes.windll.dwmapi
        # DWMWA_USE_IMMERSIVE_DARK_MODE = 20
        dark_val = ctypes.c_int(1 if is_dark else 0)
        dwmapi.DwmSetWindowAttribute(
            hwnd, 20, ctypes.byref(dark_val), ctypes.sizeof(dark_val)
        )
        # DWMWA_WINDOW_CORNER_PREFERENCE = 33, DWMWCP_ROUND = 2
        corner_pref = ctypes.c_int(2)
        dwmapi.DwmSetWindowAttribute(
            hwnd, 33, ctypes.byref(corner_pref), ctypes.sizeof(corner_pref)
        )
        # DWMWA_CAPTION_COLOR = 35 (Win11 22000+ 标题栏背景融合)
        t = get_tokens(is_dark)
        caption_color = ctypes.c_int(int(t["caption_hex"], 16))
        dwmapi.DwmSetWindowAttribute(
            hwnd, 35, ctypes.byref(caption_color), ctypes.sizeof(caption_color)
        )
    except Exception:
        pass


def build_stylesheet(is_dark: bool) -> str:
    t = get_tokens(is_dark)
    return f"""
    QMainWindow, QDialog {{
        background-color: {t["bg"]};
        color: {t["text"]};
        font-family: "Segoe UI Variable", "Segoe UI", "Microsoft YaHei UI", "Microsoft YaHei", sans-serif;
        font-size: 13px;
    }}

    QWidget {{
        color: {t["text"]};
        font-family: "Segoe UI Variable", "Segoe UI", "Microsoft YaHei UI", "Microsoft YaHei", sans-serif;
    }}

    /* ----- 顶部菜单栏与弹出菜单 ----- */
    QMenuBar {{
        background-color: {t["bg"]};
        color: {t["text"]};
        border-bottom: 1px solid {t["border"]};
        padding: 4px 8px;
        spacing: 4px;
    }}
    QMenuBar::item {{
        background: transparent;
        padding: 5px 11px;
        border-radius: 6px;
        color: {t["text"]};
    }}
    QMenuBar::item:selected, QMenuBar::item:pressed {{
        background-color: {t["card_hover"]};
    }}
    QMenu {{
        background-color: {t["surface"]};
        border: 1px solid {t["border_strong"]};
        border-radius: 10px;
        padding: 6px;
        color: {t["text"]};
    }}
    QMenu::item {{
        padding: 7px 26px 7px 14px;
        border-radius: 6px;
        margin: 1px 0px;
    }}
    QMenu::item:selected {{
        background-color: {t["accent_soft"]};
        color: {t["accent"]};
    }}
    QMenu::item:disabled {{
        color: {t["text_muted"]};
    }}
    QMenu::separator {{
        height: 1px;
        background: {t["border"]};
        margin: 5px 8px;
    }}

    /* ----- 卡片分组框 ----- */
    QGroupBox {{
        background-color: {t["card"]};
        border: 1px solid {t["border"]};
        border-radius: 12px;
        margin-top: 14px;
        padding: 16px 14px 12px 14px;
        font-weight: 600;
        color: {t["text"]};
    }}
    QGroupBox::title {{
        subcontrol-origin: margin;
        subcontrol-position: top left;
        left: 12px;
        top: 4px;
        padding: 0 6px;
        background-color: {t["bg"]};
        color: {t["accent"]};
        font-size: 12px;
        font-weight: 600;
    }}

    /* ----- 按钮体系 ----- */
    QPushButton {{
        background-color: {t["card"]};
        color: {t["text"]};
        border: 1px solid {t["border_strong"]};
        border-radius: 8px;
        padding: 6px 14px;
        font-weight: 500;
        min-height: 20px;
    }}
    QPushButton:hover {{
        background-color: {t["card_hover"]};
        border-color: {t["accent"]};
    }}
    QPushButton:pressed {{
        background-color: {t["accent_soft"]};
    }}
    QPushButton:disabled {{
        color: {t["text_muted"]};
        border-color: {t["border"]};
        background-color: {t["bg"]};
    }}
    QPushButton[variant="primary"] {{
        background-color: {t["accent"]};
        color: {t["accent_fg"]};
        border: none;
        font-weight: 600;
    }}
    QPushButton[variant="primary"]:hover {{
        background-color: {t["accent_hover"]};
    }}
    QPushButton[variant="primary"]:pressed {{
        background-color: {t["accent_pressed"]};
    }}
    QPushButton[variant="ghost"] {{
        background-color: transparent;
        border: 1px solid transparent;
        color: {t["text_muted"]};
        padding: 5px 10px;
    }}
    QPushButton[variant="ghost"]:hover {{
        background-color: {t["card_hover"]};
        color: {t["text"]};
        border-color: {t["border"]};
    }}
    QPushButton[variant="pill"] {{
        background-color: {t["card"]};
        border: 1px solid {t["border"]};
        border-radius: 10px;
        padding: 7px 10px;
        color: {t["text"]};
        font-size: 12px;
        font-weight: 500;
    }}
    QPushButton[variant="pill"]:hover {{
        background-color: {t["accent_soft"]};
        border-color: {t["accent"]};
        color: {t["accent"]};
    }}

    /* ----- 输入框 / 下拉框 / 数字微调 ----- */
    QLineEdit, QSpinBox, QComboBox, QTextEdit, QPlainTextEdit {{
        background-color: {t["input_bg"]};
        color: {t["text"]};
        border: 1px solid {t["border_strong"]};
        border-radius: 8px;
        padding: 6px 10px;
        selection-background-color: {t["accent"]};
        selection-color: {t["accent_fg"]};
    }}
    QLineEdit:focus, QSpinBox:focus, QComboBox:focus, QTextEdit:focus {{
        border: 1.5px solid {t["accent"]};
    }}
    QComboBox::drop-down {{
        border: none;
        width: 24px;
    }}
    QComboBox QAbstractItemView {{
        background-color: {t["surface"]};
        color: {t["text"]};
        border: 1px solid {t["border_strong"]};
        border-radius: 8px;
        selection-background-color: {t["accent_soft"]};
        selection-color: {t["accent"]};
        padding: 4px;
    }}

    /* ----- 复选框 / 单选框 ----- */
    QCheckBox, QRadioButton {{
        spacing: 8px;
        color: {t["text"]};
    }}
    QCheckBox::indicator {{
        width: 17px;
        height: 17px;
        border-radius: 5px;
        border: 1.5px solid {t["border_strong"]};
        background-color: {t["input_bg"]};
    }}
    QCheckBox::indicator:checked {{
        background-color: {t["accent"]};
        border: 3px solid {t["surface"]};
        outline: 1px solid {t["accent"]};
    }}
    QRadioButton::indicator {{
        width: 17px;
        height: 17px;
        border-radius: 9px;
        border: 1.5px solid {t["border_strong"]};
        background-color: {t["input_bg"]};
    }}
    QRadioButton::indicator:checked {{
        border: 5px solid {t["accent"]};
        background-color: {t["surface"]};
    }}

    /* ----- 表格 ----- */
    QTableWidget, QTableView {{
        background-color: {t["card"]};
        alternate-background-color: {t["input_bg"]};
        border: 1px solid {t["border"]};
        border-radius: 10px;
        gridline-color: {t["border"]};
        selection-background-color: {t["accent_soft"]};
        selection-color: {t["text"]};
    }}
    QHeaderView::section {{
        background-color: {t["bg"]};
        color: {t["text_muted"]};
        padding: 7px 10px;
        border: none;
        border-bottom: 1px solid {t["border"]};
        font-weight: 600;
        font-size: 12px;
    }}

    /* ----- 现代细滚动条 ----- */
    QScrollBar:vertical {{
        background: transparent;
        width: 8px;
        margin: 2px;
    }}
    QScrollBar::handle:vertical {{
        background: {t["border_strong"]};
        border-radius: 4px;
        min-height: 28px;
    }}
    QScrollBar::handle:vertical:hover {{
        background: {t["text_muted"]};
    }}
    QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical,
    QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical {{
        background: none;
        height: 0px;
    }}

    /* ----- Dashboard 专用卡片语义类 ----- */
    QFrame#qrCard {{
        background-color: {t["card"]};
        border: 1px solid {t["border"]};
        border-radius: 18px;
    }}
    QFrame#statusPill {{
        background-color: {t["card"]};
        border: 1px solid {t["border"]};
        border-radius: 14px;
    }}
    QFrame#urlPill {{
        background-color: {t["input_bg"]};
        border: 1px solid {t["border"]};
        border-radius: 10px;
    }}
    QFrame#approvalCard {{
        background-color: {t["card"]};
        border: 2px solid {t["success"]};
        border-radius: 14px;
    }}
    QLabel#infoHint {{
        color: {t["text_muted"]};
        font-size: 11px;
    }}
    QLabel#cfHint {{
        color: {t["accent"]};
        font-size: 11px;
    }}
    QLabel#brandTitle {{
        color: {t["text"]};
        font-size: 16px;
        font-weight: 700;
    }}
    QLabel#brandSub {{
        color: {t["text_muted"]};
        font-size: 11px;
    }}
    """


class _WindowChromeFilter(QObject):
    """全局事件过滤器：任意顶层窗口/对话框弹出时自动应用 Win11 DWM 标题栏与圆角。"""

    def __init__(self, is_dark: bool, parent=None):
        super().__init__(parent)
        self.is_dark = is_dark

    def eventFilter(self, obj, event):
        if event.type() == QEvent.Type.Show and isinstance(obj, QWidget) and obj.isWindow():
            # 忽略无边框透明悬浮窗（如 HudWindow），避免 DWM 给它加系统边框
            if not (obj.windowFlags() & obj.windowFlags().FramelessWindowHint):
                apply_window_chrome(obj, self.is_dark)
        return super().eventFilter(obj, event)


_chrome_filter: _WindowChromeFilter | None = None


def apply_app_theme(app: QApplication, theme_mode: str = "system") -> bool:
    """应用全局现代 Fluent 主题，返回当前生效的 is_dark。"""
    global _chrome_filter
    is_dark = resolve_is_dark(theme_mode)
    t = get_tokens(is_dark)

    # 基础 QPalette 对齐（保证 AboutDialog 等依赖 QPalette 的控件在深色模式下同样清晰）
    palette = QPalette()
    palette.setColor(QPalette.Window, QColor(t["bg"]))
    palette.setColor(QPalette.WindowText, QColor(t["text"]))
    palette.setColor(QPalette.Base, QColor(t["input_bg"]))
    palette.setColor(QPalette.AlternateBase, QColor(t["card"]))
    palette.setColor(QPalette.Text, QColor(t["text"]))
    palette.setColor(QPalette.Button, QColor(t["card"]))
    palette.setColor(QPalette.ButtonText, QColor(t["text"]))
    palette.setColor(QPalette.Highlight, QColor(t["accent"]))
    palette.setColor(QPalette.HighlightedText, QColor(t["accent_fg"]))
    palette.setColor(QPalette.PlaceholderText, QColor(t["text_muted"]))
    palette.setColor(QPalette.Disabled, QPalette.WindowText, QColor(t["text_muted"]))
    app.setPalette(palette)

    font = QFont("Microsoft YaHei UI", 9)
    app.setFont(font)
    app.setStyleSheet(build_stylesheet(is_dark))

    if _chrome_filter is None:
        _chrome_filter = _WindowChromeFilter(is_dark, app)
        app.installEventFilter(_chrome_filter)
    else:
        _chrome_filter.is_dark = is_dark

    for win in app.topLevelWidgets():
        if not (win.windowFlags() & win.windowFlags().FramelessWindowHint):
            apply_window_chrome(win, is_dark)

    return is_dark
