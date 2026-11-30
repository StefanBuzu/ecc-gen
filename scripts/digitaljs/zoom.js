// Zoom for the circuit drawing: - and + buttons, a slider, "Fit all", "100%", and Ctrl + mouse wheel (around the mouse pointer).
// setupZoom(paper) is called by the page with the DigitalJS paper. It uses the same calls as DigitalJS itself: paper.scale()
// and then paper.fitToContent(), so the frame around the drawing gets the right scrollbars at every zoom.
// A big circuit starts zoomed out so that its width is in the frame (not below 30 %). `?zoom=0.3` in the address sets a start zoom (30%).

function setupZoom(paper) {
  const frame = $("#frame");
  const STEP = 1.1; // every step of the slider is 10 %, as in the zoom of DigitalJS
  const MIN = 0.02, MAX = 8;
  let zoom = 1;

  function show() {
    $("#zslider").val(Math.round(Math.log(zoom) / Math.log(STEP)));
    $("#zval").text(Math.round(zoom * 100) + "%");
  }

  // zoom to z, keeping the point of the drawing that is at (mx, my) in the frame where it is
  function setZoom(z, mx, my) {
    z = Math.min(Math.max(z, MIN), MAX);
    const px = (frame.scrollLeft() + mx) / zoom, py = (frame.scrollTop() + my) / zoom;
    zoom = z;
    paper.scale(z, z);
    paper.fitToContent({ padding: 30, allowNewOrigin: "any" });
    frame.scrollLeft(px * z - mx);
    frame.scrollTop(py * z - my);
    show();
  }
  const middle = () => [frame[0].clientWidth / 2, frame[0].clientHeight / 2];

  // "Fit all": all of the circuit in the frame. A tall circuit (many symbols) can become tiny, then "Fit width" is the better one
  function fitAll() {
    const box = paper.model.getBBox();
    if (!box || !box.width || !box.height) return;
    setZoom(Math.min((frame[0].clientWidth - 70) / box.width, (frame[0].clientHeight - 70) / box.height), 0, 0);
    frame.scrollLeft(0);
    frame.scrollTop(0);
  }

  // "Fit width": the whole width of the circuit in the frame, scroll down for the rest. With `start` the start zoom is
  // never below 30 % and never above 100 %: a big circuit starts readable, a small one stays at 100 %
  function fitWidth(start) {
    const box = paper.model.getBBox();
    if (!box || !box.width) return;
    const z = (frame[0].clientWidth - 70) / box.width;
    setZoom(start ? Math.min(1, Math.max(0.3, z)) : z, 0, 0);
    frame.scrollLeft(0);
    frame.scrollTop(0);
  }

  $("#zin").on("click", () => setZoom(zoom * 1.25, ...middle()));
  $("#zout").on("click", () => setZoom(zoom / 1.25, ...middle()));
  $("#z100").on("click", () => setZoom(1, ...middle()));
  $("#zfit").on("click", () => fitAll());
  $("#zfitw").on("click", () => fitWidth(false));
  $("#zslider").on("input", (e) => setZoom(Math.pow(STEP, +e.target.value), ...middle()));
  frame[0].addEventListener("wheel", (e) => {
    if (!e.ctrlKey) return; // the wheel alone scrolls
    e.preventDefault();
    const r = frame[0].getBoundingClientRect();
    setZoom(zoom * (e.deltaY < 0 ? STEP : 1 / STEP), e.clientX - r.left, e.clientY - r.top);
  }, { passive: false });

  // the start zoom, once the drawing has been made
  const start = parseFloat(new URLSearchParams(location.search).get("zoom"));
  paper.once("render:done", () => setTimeout(() => (start > 0 ? setZoom(start, 0, 0) : fitWidth(true)), 100));
  show();
}
