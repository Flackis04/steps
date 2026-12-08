package app.steppop

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Route maths and the map page (Leaflet + OpenStreetMap tiles, no API key needed). */
object Geo {
    fun meters(a: TrackPoint, b: TrackPoint): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    /**
     * Keeps only walking: drops points reached faster than walking/running pace from both
     * neighbours (vehicle rides), then splits into walks and drops tiny fragments (< 3 points or
     * < 40 m). Also cleans routes saved before vehicle filtering existed.
     */
    fun walks(all: List<TrackPoint>): List<List<TrackPoint>> {
        fun v(a: TrackPoint, b: TrackPoint): Double = meters(a, b) / maxOf(1.0, (b.ts - a.ts) / 1000.0)
        val rideTimes = ArrayList<Long>()
        for (i in 1 until all.size) if (v(all[i - 1], all[i]) > MAX_WALK) rideTimes.add(all[i].ts)
        val keep = all.filterIndexed { i, p ->
            val vp = if (i > 0) v(all[i - 1], p) else Double.MAX_VALUE
            val vn = if (i < all.size - 1) v(p, all[i + 1]) else Double.MAX_VALUE
            val pace = minOf(vp, vn)
            if (pace > MAX_WALK) return@filterIndexed false
            // Faster than brisk walking within 3 min of a ride = the vehicle crawling or pulling away.
            val nearRide = rideTimes.any { kotlin.math.abs(it - p.ts) < 180_000L }
            !(nearRide && pace > 2.5)
        }
        val out = ArrayList<List<TrackPoint>>()
        var cur = ArrayList<TrackPoint>()
        for (p in keep) {
            val q = cur.lastOrNull()
            if (q != null && ((p.ts - q.ts) > 90_000L || v(q, p) > MAX_WALK)) {
                out.add(cur)
                cur = ArrayList()
            }
            cur.add(p)
        }
        if (cur.isNotEmpty()) out.add(cur)
        // Times when the phone was clearly in a vehicle (moving faster than anyone walks or runs).
        val fast = ArrayList<Long>()
        for (i in 1 until all.size) if (v(all[i - 1], all[i]) > MAX_WALK) fast.add(all[i].ts)
        return out.filter { s ->
            if (s.size < 3) return@filter false
            val dist = (1 until s.size).sumOf { meters(s[it - 1], s[it]) }
            if (dist < 40.0) return@filter false
            val speeds = (1 until s.size).map { v(s[it - 1], s[it]) }.sorted()
            val median = speeds[speeds.size / 2]
            val dur = s.last().ts - s.first().ts
            // A vehicle crawling between stops: typical pace above brisk walking...
            if (median > 2.8) return@filter false
            // ...or a short slow stretch sandwiched inside a ride (traffic, bus stop): riding just
            // before AND just after it. A real walk to/from the bus only touches a ride on one side.
            val rideBefore = fast.any { it in (s.first().ts - 120_000L)..s.first().ts }
            val rideAfter = fast.any { it in s.last().ts..(s.last().ts + 120_000L) }
            !(rideBefore && rideAfter && dur < 240_000L)
        }
    }

    private const val MAX_WALK = 6.0 // m/s, about 21 km/h

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun mapHtml(walks: List<List<TrackPoint>>, title: String, summary: String): String {
        val data = walks.joinToString(",", "[", "]") { w ->
            w.joinToString(",", "[", "]") { String.format(Locale.US, "[%.6f,%.6f,%d]", it.lat, it.lon, it.ts) }
        }
        return PAGE.replace("__DATA__", data).replace("__TITLE__", esc(title)).replace("__SUMMARY__", esc(summary))
    }

    private const val PAGE = """<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css">
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<style>
html,body,#m{height:100%;margin:0;background:#0d0f14;font-family:sans-serif}
#h{position:absolute;z-index:1000;top:0;left:0;right:0;padding:44px 16px 12px;color:#f4f6fa;
   background:linear-gradient(#0d0f14ee,#0d0f1400)}
#h b{font-size:18px} #h div{color:#8c95a8;font-size:13px;margin-top:2px}
.leaflet-tile-pane{filter:invert(1) hue-rotate(180deg) brightness(.85) contrast(.9)}
.leaflet-container{background:#0d0f14}
.leaflet-tooltip.lbl{background:#161920;color:#f4f6fa;border:0;font-weight:bold;box-shadow:none}
.leaflet-tooltip.tick{background:#161920cc;color:#f4f6fa;border:0;font-size:11px;padding:1px 5px;box-shadow:none}
.leaflet-tooltip-top:before,.leaflet-tooltip-right:before{display:none}
#err{display:none;position:absolute;top:45%;width:100%;text-align:center;color:#8c95a8}
</style></head><body>
<div id="h"><b>__TITLE__</b><div>__SUMMARY__ · tap the route to see the time</div></div>
<div id="m"></div><div id="err">The map needs an internet connection.</div>
<script>
if (typeof L === 'undefined') { document.getElementById('err').style.display = 'block'; }
else {
var W = __DATA__;
var P = [].concat.apply([], W);
var map = L.map('m', {zoomControl: false});
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',
  {maxZoom: 19, attribution: '&copy; OpenStreetMap contributors'}).addTo(map);
function t(ms) { var d = new Date(ms); return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2); }
var t0 = P[0][2], t1 = P[P.length - 1][2];
function col(ts) { // teal (morning) -> green -> gold (evening)
  var f = (ts - t0) / Math.max(1, t1 - t0), a, b, k;
  if (f < 0.5) { a = [34,211,238]; b = [92,255,143]; k = f * 2; } else { a = [92,255,143]; b = [255,197,61]; k = (f - 0.5) * 2; }
  return 'rgb(' + a.map(function (v, i) { return Math.round(v + (b[i] - v) * k); }).join(',') + ')';
}
var labels = [];
function room(ll) { // keep permanent labels from piling on top of each other
  for (var k = 0; k < labels.length; k++) if (map.distance(labels[k], ll) < 120) return false;
  labels.push(ll); return true;
}
W.forEach(function (s, si) {
  for (var i = 1; i < s.length; i++)
    L.polyline([[s[i-1][0], s[i-1][1]], [s[i][0], s[i][1]]], {color: col(s[i][2]), weight: 5, opacity: 0.95}).addTo(map);
  var e = s[s.length - 1];
  var a = [s[0][0], s[0][1]], b = [e[0], e[1]];
  L.circleMarker(a, {radius: 7, color: '#fff', weight: 2, fillColor: '#22D3EE', fillOpacity: 1})
    .bindTooltip('Walk ' + (si + 1) + ' start ' + t(s[0][2]), {permanent: room(a), direction: 'top', className: 'lbl'}).addTo(map);
  L.circleMarker(b, {radius: 7, color: '#fff', weight: 2, fillColor: '#FFC53D', fillOpacity: 1})
    .bindTooltip('End ' + t(e[2]), {permanent: room(b), direction: 'top', className: 'lbl'}).addTo(map);
  var last = s[0][2];
  for (var j = 1; j < s.length - 1; j++) if (s[j][2] - last >= 600000) {
    last = s[j][2];
    var c = [s[j][0], s[j][1]];
    L.circleMarker(c, {radius: 4, color: '#0d0f14', weight: 1, fillColor: '#fff', fillOpacity: 1})
      .bindTooltip(t(s[j][2]), {permanent: room(c), direction: 'right', className: 'tick'}).addTo(map);
  }
});
map.on('click', function (ev) {
  var best = null, bd = 1e18;
  P.forEach(function (p) { var d = map.distance(ev.latlng, [p[0], p[1]]); if (d < bd) { bd = d; best = p; } });
  if (best && bd < 150) L.popup().setLatLng([best[0], best[1]]).setContent('You were here at <b>' + t(best[2]) + '</b>').openOn(map);
});
if (P.length === 0) { var er = document.getElementById('err'); er.innerText = 'No walking recorded this day.'; er.style.display = 'block'; }
else if (P.length === 1) map.setView([P[0][0], P[0][1]], 16);
else map.fitBounds(L.latLngBounds(P.map(function (p) { return [p[0], p[1]]; })), {padding: [50, 50]});
}
</script></body></html>"""
}
