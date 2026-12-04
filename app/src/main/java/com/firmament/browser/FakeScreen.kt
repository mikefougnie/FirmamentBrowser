package com.firmament.browser

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * A pretend monitor.
 *
 * physicalW/H = the panel's real pixels (e.g. 2560x1440 for a 15" 2K screen)
 * osScale     = the desktop OS scaling (Windows 100% / 125% / 150%) -> devicePixelRatio
 *
 * What the page sees in CSS pixels is physical / osScale, exactly like a real desktop:
 * a 2560x1440 panel at 125% reports screen.width = 2048, devicePixelRatio = 1.25.
 */
data class FakeScreen(
    val name: String,
    val physicalW: Int,
    val physicalH: Int,
    val osScale: Double = 1.0,
    val taskbarCss: Int = 48,          // availHeight = height - taskbar, like Windows
) {
    val cssW: Int get() = (physicalW / osScale).roundToInt()
    val cssH: Int get() = (physicalH / osScale).roundToInt()

    override fun toString() =
        if (this == OFF) name else "$name — ${cssW}×${cssH} CSS @ ${osScale}x"

    companion object {
        val OFF = FakeScreen("Off (real phone screen)", 0, 0)

        val PRESETS = listOf(
            OFF,
            FakeScreen("15″ 2K laptop, 100%", 2560, 1440, 1.0),
            FakeScreen("15″ 2K laptop, 125%", 2560, 1440, 1.25),
            FakeScreen("15″ 2K laptop, 150%", 2560, 1440, 1.5),
            FakeScreen("15.6″ 1080p laptop, 125%", 1920, 1080, 1.25),
            FakeScreen("24″ 1080p monitor, 100%", 1920, 1080, 1.0),
            FakeScreen("27″ 4K monitor, 150%", 3840, 2160, 1.5),
            FakeScreen("14″ MacBook (Retina)", 3024, 1964, 2.0, taskbarCss = 25),
            FakeScreen("1366×768 budget laptop", 1366, 768, 1.0),
            FakeScreen("10.9″ iPad landscape", 2360, 1640, 2.0, taskbarCss = 0),
        )
    }

    /**
     * JavaScript that runs before any page script (document-start) and makes the page
     * believe it is on this monitor. Used by the Blink engine (WebView) and, via the
     * bundled extension, the Gecko engine.
     *
     * Layers:
     *  1. Layout: force <meta name=viewport content="width=cssW"> so CSS media queries,
     *     innerWidth, and layout all happen at the fake width. Scaled mode zooms out to
     *     fit; scrolled mode adds initial-scale=1 so you pan around at 100%.
     *  2. JS APIs: screen.*, devicePixelRatio, maxTouchPoints, orientation.
     *  3. matchMedia(): pointer/hover queries answered as a mouse+desktop would.
     */
    object DesktopSite {
        /**
         * "Desktop site" without a fake screen: lay pages out at a desktop width, as Chrome's
         * Desktop site does, so responsive sites (local ones too) show their desktop layout,
         * not only sites that check the user agent.
         */
        fun desktopScript(tabId: String) = ""${'"'}
(function(){
  window.__pdTab='${'$'}tabId';
  if(location.hostname==='appassets.androidplatform.net') return;   // Firmament's own pages (Speed Dial…) stay phone-sized
  var VP='width=1024, minimum-scale=0.1, maximum-scale=10, user-scalable=yes';
  function fixMeta(m){ if(m.getAttribute('content')!==VP) m.setAttribute('content',VP); }
  function ensureMeta(){
    var ms=document.querySelectorAll('meta[name="viewport" i]');
    if(ms.length){ ms.forEach(fixMeta); return; }
    var m=document.createElement('meta'); m.name='viewport'; m.content=VP;
    (document.head||document.documentElement).appendChild(m);
  }
  if(document.documentElement) ensureMeta();
  new MutationObserver(function(rs){
    for(var i=0;i<rs.length;i++){ var r=rs[i];
      if(r.type==='attributes'){ if(r.target.matches&&r.target.matches('meta[name="viewport" i]')) fixMeta(r.target); }
      else for(var j=0;j<r.addedNodes.length;j++){ var n=r.addedNodes[j]; if(n.nodeType===1&&(n.tagName==='META'||n.tagName==='HEAD')) ensureMeta(); }
    }
  }).observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['content','name']});
})();""${'"'}
    }

    fun pageScript(tabId: String, scrolled: Boolean = false): String {
        if (this == OFF) return "window.__pdTab='$tabId';"
        return """
(function(){
  window.__pdTab='$tabId';
  var W=$cssW, H=$cssH, DPR=$osScale, AH=${cssH - taskbarCss};
  function def(o,p,v){ try{ Object.defineProperty(o,p,{get:function(){return v;},configurable:true}); }catch(e){} }

  // ---- 1. Layout viewport ----
  var VP='width='+W+(${scrolled}?', initial-scale=1':'')+', minimum-scale=0.05, maximum-scale=10, user-scalable=yes';
  function fixMeta(m){ if(m.getAttribute('content')!==VP) m.setAttribute('content',VP); }
  function ensureMeta(){
    var ms=document.querySelectorAll('meta[name="viewport" i]');
    if(ms.length){ ms.forEach(fixMeta); return; }
    var m=document.createElement('meta'); m.name='viewport'; m.content=VP;
    (document.head||document.documentElement).appendChild(m);
  }
  if(document.documentElement) ensureMeta();
  new MutationObserver(function(rs){
    for(var i=0;i<rs.length;i++){
      var r=rs[i];
      if(r.type==='attributes'){ if(r.target.matches&&r.target.matches('meta[name="viewport" i]')) fixMeta(r.target); }
      else for(var j=0;j<r.addedNodes.length;j++){
        var n=r.addedNodes[j];
        if(n.nodeType===1&&(n.tagName==='META'||n.tagName==='HEAD')) ensureMeta();
      }
    }
  }).observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['content','name']});

  // ---- 2. JS-visible screen ----
  var S=Screen.prototype;
  def(S,'width',W); def(S,'height',H); def(S,'availWidth',W); def(S,'availHeight',AH);
  def(S,'availLeft',0); def(S,'availTop',0); def(S,'colorDepth',24); def(S,'pixelDepth',24);
  def(window,'devicePixelRatio',DPR);
  def(window,'outerWidth',W); def(window,'outerHeight',AH);
  def(window,'screenX',0); def(window,'screenY',0);
  def(Navigator.prototype,'maxTouchPoints',0);
  if(window.ScreenOrientation){ def(ScreenOrientation.prototype,'type', W>=H?'landscape-primary':'portrait-primary'); def(ScreenOrientation.prototype,'angle',0); }
  try{ delete Window.prototype.ontouchstart; delete window.ontouchstart; delete Document.prototype.ontouchstart; delete HTMLElement.prototype.ontouchstart; }catch(e){}
  if(window.TouchEvent){ try{ window.TouchEvent=undefined; }catch(e){} }

  // ---- 3. matchMedia: answer like a desktop with a mouse ----
  var TRUE_Q='(min-width: 0px)', FALSE_Q='(max-width: 0px)';
  function rewrite(q){
    return String(q)
      .replace(/\(\s*(any-)?pointer\s*:\s*fine\s*\)/gi,TRUE_Q)
      .replace(/\(\s*(any-)?pointer\s*:\s*(coarse|none)\s*\)/gi,FALSE_Q)
      .replace(/\(\s*(any-)?hover\s*:\s*hover\s*\)/gi,TRUE_Q)
      .replace(/\(\s*(any-)?hover\s*:\s*none\s*\)/gi,FALSE_Q)
      .replace(/\(\s*(any-)?(pointer|hover)\s*\)/gi,TRUE_Q)
      .replace(/\(\s*(max-|min-)?device-width\s*:\s*([\d.]+)px\s*\)/gi,function(_,mm,v){
        v=+v; var ok= mm==='max-'? W<=v : mm==='min-'? W>=v : W===v; return ok?TRUE_Q:FALSE_Q; })
      .replace(/\(\s*(max-|min-)?device-height\s*:\s*([\d.]+)px\s*\)/gi,function(_,mm,v){
        v=+v; var ok= mm==='max-'? H<=v : mm==='min-'? H>=v : H===v; return ok?TRUE_Q:FALSE_Q; })
      .replace(/\(\s*(max-|min-)?(-webkit-)?(device-pixel-ratio|resolution)\s*:\s*([\d.]+)(dppx|x)?\s*\)/gi,function(_,mm,wk,f,v){
        v=+v; var ok= mm==='max-'? DPR<=v : mm==='min-'? DPR>=v : DPR===v; return ok?TRUE_Q:FALSE_Q; });
  }
  var mm=window.matchMedia;
  window.matchMedia=function(q){ var r=mm.call(window,rewrite(q)); try{ Object.defineProperty(r,'media',{value:String(q)}); }catch(e){} return r; };
})();
""".trimIndent()
    }
}

/**
 * Holds the tab's view and, when a fake screen is on, shapes it to the monitor's
 * aspect ratio (letterboxed on a dark "desk"). Because the page is laid out at cssW
 * and zoomed to fit the frame's width, the frame's aspect ratio is what makes
 * window.innerHeight come out as cssH — i.e. a true scaled-down monitor.
 */
class MonitorFrame(context: Context) : FrameLayout(context) {
    var screen: FakeScreen = FakeScreen.OFF
        set(value) { field = value; requestLayout() }

    /** false = monitor shape (exact innerHeight); true = fill the phone, taller/shorter than the monitor */
    var fill = false
        set(value) { field = value; requestLayout() }

    init { setBackgroundColor(Color.rgb(24, 24, 28)) }

    /** Called on every finger-down on the page, before the page sees it (used to give it keyboard focus). */
    var onTouchDown: (() -> Unit)? = null

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) onTouchDown?.invoke()
        return super.dispatchTouchEvent(ev)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        val availH = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(availW, availH)
        var w = availW; var h = availH
        if (screen != FakeScreen.OFF && !fill) {
            val ratio = screen.cssW.toDouble() / screen.cssH
            if (availW / ratio <= availH) h = (availW / ratio).roundToInt()
            else w = (availH * ratio).roundToInt()
        }
        val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(ws, hs)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val c: View = getChildAt(i)
            val left = (width - c.measuredWidth) / 2
            val top = (height - c.measuredHeight) / 2
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
        }
    }
}
