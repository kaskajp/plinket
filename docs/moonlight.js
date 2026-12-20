(() => {
    const hero = document.querySelector(".hero");
    const canvas = hero.querySelector("canvas");
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    const motion = hero.querySelector(".motion");
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");
    const mobile = matchMedia(hero.querySelector("source").media);
    let paused = reduced.matches;
    let visible = false;
    let elapsed = 0;
    let previous = 0;
    let frame;

    // The mobile artwork keeps the rightmost 1059 pixels of the 1983 × 793 scene.
    function setCrop() {
        const width = mobile.matches ? 1059 : 1983;
        canvas.width = Math.round(width / 2);
        canvas.height = 397;
        ctx.scale(canvas.width / width, canvas.height / 793);
        ctx.translate(width - 1983, 0);
        if (elapsed) paint(elapsed);
    }

    function halo(x, y, radius, color) {
        const light = ctx.createRadialGradient(x, y, 0, x, y, radius);
        light.addColorStop(0, color);
        light.addColorStop(1, "transparent");
        ctx.fillStyle = light;
        ctx.fillRect(x - radius, y - radius, radius * 2, radius * 2);
    }

    const stars = [[699, 55], [886, 94], [988, 117], [1086, 57], [1129, 22],
        [1189, 28], [1317, 36], [1384, 123], [1439, 78], [1496, 26], [1623, 75], [1637, 27]];

    function starlight(time) {
        stars.forEach(([x, y], i) => {
            const light = Math.max(0, Math.sin(time * (1.1 + i % 4 * .3) + i * 4)) ** 4;
            if (light < .02) return;
            ctx.globalAlpha = light;
            halo(x, y, 19, "#f5bfffaa");
            ctx.fillStyle = "#fff4ff";
            const size = Math.round(3 + 7 * light);
            ctx.fillRect(x - 1, y - size, 2, size * 2);
            ctx.fillRect(x - size, y - 1, size * 2, 2);
        });
        ctx.globalAlpha = .14 + .08 * Math.sin(time * 1.2);
        halo(1227, 132, 105, "#ffcbff");
    }

    const windows = [842, 901, 952, 995, 1045, 1104, 1167, 1330, 1365, 1392, 1432];

    function reflections(time) {
        for (let i = 0; i < 145; i++) {
            const moon = i >= 88;
            const depth = (i * .618 + time * .052) % 1;
            const phase = i * 3.7 + time * (1.7 + i % 5 * .35);
            const crest = .5 + .5 * Math.sin(phase);
            const center = moon ? 1227 + (i * 43 % 90 - 45) * depth : windows[i % windows.length];
            const x = center + Math.sin(phase * .37) * (moon ? 16 : 6);
            const y = 504 + depth * (moon ? 113 : 65);
            const length = (moon ? 42 : 16) * (.25 + crest) * (.45 + depth);
            ctx.globalAlpha = Math.sin(depth * Math.PI) * crest * .8;
            ctx.fillStyle = moon ? (i % 2 ? "#ffc1fc" : "#ffa5cd") : "#ffbc87";
            ctx.fillRect(Math.round(x - length / 2), Math.round(y), length, 2);
        }
    }

    function cassette(time) {
        ctx.globalAlpha = .55 + .3 * Math.sin(time * 3.6);
        halo(1855, 539, 16, "#ff8424");
        ctx.globalAlpha = 1;
        for (const [x, y] of [[1765, 564], [1806, 566]]) {
            ctx.fillStyle = "#210d35";
            ctx.fillRect(x - 5, y - 5, 10, 10);
            ctx.fillStyle = "#ffb8ec";
            for (let i = 0; i < 3; i++) {
                const angle = time * 2.8 + i * Math.PI * 2 / 3;
                ctx.fillRect(x + 5 * Math.cos(angle) - 1, y + 5 * Math.sin(angle) - 1, 3, 3);
            }
        }
    }

    function petals(time) {
        for (let i = 0; i < 7; i++) {
            const progress = (i / 7 + time / (9 + i * .7)) % 1;
            const flutter = progress * 18 + i * 2;
            const x = 1810 + i * 30 - progress * (190 + i * 36) + 32 * Math.sin(flutter);
            const y = 40 + progress * 540 + 10 * Math.cos(flutter);
            ctx.globalAlpha = Math.min(1, progress * 8, (1 - progress) * 5);
            ctx.fillStyle = i % 2 ? "#f5a1dd" : "#d184f3";
            ctx.fillRect(x, y, 7, 4);
            ctx.fillRect(x + 5 * Math.cos(flutter), y - 3, 5, 4);
        }
    }

    function paint(time) {
        ctx.clearRect(0, 0, 1983, 793);
        starlight(time);
        reflections(time);
        cassette(time);
        petals(time);
    }

    function animate(now) {
        frame = requestAnimationFrame(animate);
        const delta = now - previous;
        if (delta < 1000 / 24) return;
        elapsed += delta / 1000;
        previous = now;
        paint(elapsed);
    }

    function update() {
        cancelAnimationFrame(frame);
        const playing = visible && !document.hidden && !paused;
        hero.classList.toggle("playing", playing);
        motion.setAttribute("aria-label", paused ? "Play animation" : "Pause animation");
        motion.querySelector("path").setAttribute("d", paused ? "M5 2l11 7-11 7z" : "M4 3h4v12H4zM11 3h4v12h-4z");
        if (!playing) return;
        previous = performance.now();
        frame = requestAnimationFrame(animate);
    }

    motion.addEventListener("click", () => {
        paused = !paused;
        update();
    });
    reduced.addEventListener("change", () => {
        paused = reduced.matches;
        update();
    });
    mobile.addEventListener("change", setCrop);
    document.addEventListener("visibilitychange", update);
    new IntersectionObserver(([entry]) => {
        visible = entry.isIntersecting;
        update();
    }).observe(canvas);

    setCrop();
    update();
    motion.hidden = false;
})();
