const sources = new Set(["www.leagueoflegends.com", "mobalytics.gg", "wiki.leagueoflegends.com", "www.youtube.com"]);

export function referenceUrl(value) {
    try {
        const url = new URL(value);
        if (url.protocol === "https:" && !url.username && !url.password && sources.has(url.host)) return url.href;
    } catch { /* Local source names remain plain text. */ }
}

export function renderKnowledge(container, advice) {
    if (!advice) return;
    const section = document.createElement("section");
    section.className = "knowledge";
    const heading = document.createElement("h3");
    heading.textContent = "复盘建议与来源";
    const note = document.createElement("p");
    note.textContent = advice.status + (advice.mode === "KEYWORD" ? " 向量不可用，已使用关键词检索。" : "");
    section.append(heading, note);
    for (const card of advice.cards) {
        const row = document.createElement("article");
        const label = document.createElement("strong");
        label.textContent = [card.category, card.hero].filter(Boolean).join(" · ");
        const fact = document.createElement("p");
        fact.textContent = card.fact;
        const check = document.createElement("p");
        check.textContent = card.check;
        const url = referenceUrl(card.url);
        const source = document.createElement(url ? "a" : "small");
        source.textContent = "来源 · " + card.source + (url ? "" : " · " + card.url);
        if (url) {
            source.href = url;
            source.target = "_blank";
            source.rel = "noopener noreferrer";
        }
        row.append(label, fact, check, source);
        section.append(row);
    }
    container.append(section);
}
