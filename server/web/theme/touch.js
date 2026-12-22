// Touch screens (tablets, phones): a long press does what a right-click does on the map.
//
// Google Maps doesn't send "rightclick" from a finger, and HARIS opens its drone, task and allocation popups on
// right-click. This wraps google.maps.event.addListener so that every "rightclick" listener (map, markers, lines,
// rectangles, including jquery.ui.map's .rightclick()) also fires after a finger rests ~0.55 s without moving.
// If the browser does turn the long press into a right-click as well, only the first of the two runs.
// The click that follows a long press (the page's and Google Maps' own) is skipped, so lifting the finger doesn't
// also select or deselect.
//
// window.MG_TOUCH.lastPointer is "touch", "pen" or "mouse": what the person last pressed with.
// Include straight after theme/basemap.js, before any HARIS map code runs.
(function () {
    var g = window.google;
    var touch = window.MG_TOUCH = {lastPointer: "mouse", HOLD_MS: 550, SLOP_PX: 10};
    document.addEventListener("pointerdown", function (e) { touch.lastPointer = e.pointerType || "mouse"; }, true);
    document.addEventListener("touchstart", function () { touch.lastPointer = "touch"; }, {capture: true, passive: true});
    if (!g || !g.maps || !g.maps.event || g.maps.event.__mgLongPress) return;

    var ev = g.maps.event;
    var addListener = ev.addListener;
    var pending = null;          // {timer, x, y}
    var swallowUntil = 0;

    function point(domEvent) {
        var t = domEvent && (domEvent.touches && domEvent.touches[0] || domEvent.changedTouches && domEvent.changedTouches[0]);
        var p = t || domEvent;
        return p && p.clientX != null ? [p.clientX, p.clientY] : null;
    }
    function isTouch(domEvent) {
        if (!domEvent) return touch.lastPointer !== "mouse";
        if (domEvent.pointerType) return domEvent.pointerType !== "mouse";
        if (/^touch/.test(domEvent.type)) return true;
        return touch.lastPointer !== "mouse";
    }
    function cancel() {
        if (pending) { clearTimeout(pending.timer); pending = null; }
    }
    document.addEventListener("touchmove", function (e) {
        if (!pending || !pending.x) return;
        var p = point(e);
        if (p && Math.abs(p[0] - pending.x) + Math.abs(p[1] - pending.y) > touch.SLOP_PX) cancel();
    }, {capture: true, passive: true});
    document.addEventListener("pointermove", function (e) {
        if (!pending || !pending.x || e.pointerType === "mouse") return;
        if (Math.abs(e.clientX - pending.x) + Math.abs(e.clientY - pending.y) > touch.SLOP_PX) cancel();
    }, true);
    ["touchend", "touchcancel", "pointerup", "pointercancel"].forEach(function (n) {
        document.addEventListener(n, function () { cancel(); }, true);
    });
    // Lifting the finger after a long press shouldn't also count as a tap
    document.addEventListener("click", function (e) {
        if (Date.now() < swallowUntil) { e.stopPropagation(); e.preventDefault(); }
    }, true);

    function addLongPress(instance, handler) {
        var list = instance.__mgLongPress;
        if (!list) {
            list = instance.__mgLongPress = [];
            var start = function (e) {
                var dom = e && e.domEvent;
                if (!isTouch(dom)) return;
                cancel();
                var p = point(dom) || [0, 0];
                pending = {x: p[0], y: p[1], timer: setTimeout(function () {
                    pending = null;
                    if (Date.now() - (instance.__mgRightClickAt || 0) < 800) return;   // the browser already did it
                    instance.__mgLongPressAt = Date.now();
                    swallowUntil = Date.now() + 700;
                    if (navigator.vibrate) try { navigator.vibrate(20); } catch (x) { /* not allowed */ }
                    list.forEach(function (h) { h.call(instance, e); });
                }, touch.HOLD_MS)};
            };
            instance.__mgLongPressStart = start;
            addListener.call(ev, instance, "mousedown", start);
            ["mouseup", "dragstart", "drag"].forEach(function (n) { addListener.call(ev, instance, n, cancel); });
            if (instance instanceof g.maps.Map) {
                ["dragstart", "zoom_changed"].forEach(function (n) { addListener.call(ev, instance, n, cancel); });
            }
        }
        list.push(handler);
    }

    ev.addListener = function (instance, name, handler) {
        if (name === "click" && typeof handler === "function") {
            // Google Maps makes its own click from the finger lifting; skip it after a long press
            var plain = handler;
            return addListener.call(this, instance, name, function () {
                if (Date.now() < swallowUntil) return;
                return plain.apply(this, arguments);
            });
        }
        if (name !== "rightclick" || !instance || typeof handler !== "function") return addListener.apply(this, arguments);
        var once = function () {
            if (Date.now() - (instance.__mgLongPressAt || 0) < 800) return;   // the long press already did it
            instance.__mgRightClickAt = Date.now();
            return handler.apply(this, arguments);
        };
        var listener = addListener.call(this, instance, name, once);
        try { addLongPress(instance, handler); } catch (e) { /* the right-click still works */ }
        return listener;
    };
    // Keep the long presses in step when listeners are cleared
    var clearListeners = ev.clearListeners, clearInstanceListeners = ev.clearInstanceListeners;
    ev.clearListeners = function (instance, name) {
        if (instance && instance.__mgLongPress && name === "rightclick") instance.__mgLongPress.length = 0;
        var out = clearListeners.apply(this, arguments);
        if (instance && name === "mousedown" && instance.__mgLongPressStart) addListener.call(ev, instance, "mousedown", instance.__mgLongPressStart);
        return out;
    };
    ev.clearInstanceListeners = function (instance) {
        if (instance) { delete instance.__mgLongPress; delete instance.__mgLongPressStart; }
        return clearInstanceListeners.apply(this, arguments);
    };
    ev.__mgLongPress = true;
})();
