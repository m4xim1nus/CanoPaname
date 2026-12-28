#!/usr/bin/env python3
"""Génère `docs/tips/index.html` : toutes les phrases de l'écran de chargement, à lire.

    python3 tools/build_tips_preview.py

Page autonome : l'écran de chargement en grandeur nature, puis les phrases par
catégorie, chacune avec sa source dépliable. Toucher une phrase la marque « à
revoir » ; « Copier la liste » donne les identifiants à recoller dans une session.

L'app ne s'en sert pas. À relancer après `splash_tips.py`.
"""
from __future__ import annotations

import json

from splash_tips import ASSETS_DIR, CATEGORIES, ROOT, SORTIE, SOURCE

PAGE = ROOT / "docs" / "tips" / "index.html"

TITRES = {
    "intro": ("Au premier lancement", "Dix phrases, toujours dans cet ordre."),
    "terrain": ("À essayer dans la rue", "De quoi reconnaître un arbre en levant la tête."),
    "botanique": ("Drôles d'arbres", "Ce qu'ils font, d'où ils viennent, comment on les a nommés."),
    "history": ("Paris et ses arbres", "Sept siècles de plantations, d'abattages et de paris."),
    "popculture": ("Livres, films, jeux", "Les arbres célèbres, et ceux qui les ont croisés."),
    "dataset": ("Dans l'inventaire", "Chiffres recalculés à chaque mise à jour des données."),
    "app": ("L'app elle-même", "Ce qu'elle sait faire, et ce qu'elle ne sait pas."),
    "player": ("Selon ton herbier", "Avec tes propres chiffres. Ici, un exemple."),
}
EXEMPLE = {"speciesCount": "12", "remarquableCount": "3", "daysSinceFirst": "37"}

GABARIT = r"""<!DOCTYPE html>
<html lang="fr"><head><meta charset="utf-8">
<title>Phrases de chargement</title>
<meta name="claude:search" content="Toutes les phrases de l'écran de chargement de CanoPaname, une app de chasse aux arbres parisiens. On les lit par catégorie, on déplie leur source, on marque celles à revoir et on copie la liste. Page verte et crème, avec l'écran de chargement qui défile en haut. Splash tips, fun facts, relecture.">
<meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600&family=Figtree:wght@400;600&display=swap">
<style>
:root{color-scheme:light dark;--bg:light-dark(#fbf8ef,#14170f);--ink:light-dark(#1f1c14,#e7e4d6);--doux:light-dark(#4f4a3c,#c9c7b5);--trait:light-dark(#cbc4b0,#44493a);--vert:light-dark(#236b28,#9bd49a);--marque:light-dark(#f2e2b9,#4a3f21);--ecran:#2e7d32}
:root[data-theme=light]{color-scheme:light}:root[data-theme=dark]{color-scheme:dark}
*{box-sizing:border-box;min-width:0}
html{scroll-padding-top:76px;scroll-behavior:smooth}
body{margin:0;background:var(--bg);color:var(--ink);font:16px/1.5 Figtree,system-ui,sans-serif;overflow-x:clip}
h1,h2{font-family:Fraunces,Georgia,serif;font-weight:600;line-height:1.05;margin:0;text-wrap:balance}
button{font:600 16px/1 Figtree,system-ui,sans-serif;min-height:44px;padding:0 18px;border-radius:22px;border:0;cursor:pointer}
:focus-visible{outline:3px solid #c9a227;outline-offset:2px}
.large{padding-inline:max(5vw,16px)}.large>*{max-width:1160px;margin-inline:auto}
header{background:var(--ecran);color:#fff;padding-block:clamp(24px,4vw,52px)}
header>div{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,360px);gap:32px clamp(24px,6vw,88px);align-items:center}
h1{font-size:clamp(34px,5.4vw,52px)}header p{max-width:44ch;margin:16px 0 0}
#ecran{background:#256a29;border-radius:32px;padding:28px 28px 24px;text-align:center}
#ecran svg{width:128px;height:128px;display:block;margin:0 auto 4px;animation:sway 5s ease-in-out infinite alternate;transform-origin:50% 85%}
@keyframes sway{from{transform:rotate(-3deg)}to{transform:rotate(3deg)}}
#ecran b{font:600 36px/1.1 Fraunces,Georgia,serif}
#phrase{height:84px;margin:20px 0 18px;display:grid;place-items:center;font-size:14px;line-height:20px;white-space:pre-line}
#autre{background:#f5f1e6;color:#0c2b0f}
nav{position:sticky;top:0;z-index:2;background:var(--bg);border-bottom:1px solid var(--trait)}
nav div{display:flex;gap:4px;overflow-x:auto;padding-block:8px}
nav a{flex:none;color:var(--ink);text-decoration:none;padding:10px 12px;border-radius:22px;min-height:44px}nav a:hover{background:var(--marque)}
section{padding-block:clamp(32px,5vw,60px) 0}h2{font-size:clamp(26px,3.6vw,36px)}section>p{color:var(--doux);margin-block:8px 20px}
ul{list-style:none;padding:0;margin-block:0;columns:320px;column-gap:40px}
li{break-inside:avoid;border-top:1px solid var(--trait);padding:12px 0 6px}
li button{all:unset;cursor:pointer;display:block;width:100%;white-space:pre-line;font-size:17px;border-radius:6px}
li button:focus-visible{outline:3px solid #c9a227;outline-offset:4px}
li button[aria-pressed=true]{background:var(--marque);box-shadow:0 0 0 6px var(--marque)}
details{font-size:14px;color:var(--doux);overflow-wrap:anywhere}summary{cursor:pointer;padding:8px 0;width:max-content}details p{margin:0 0 10px}
footer{position:sticky;bottom:0;background:var(--ecran);color:#fff;margin-top:56px;padding-block:12px}
footer>div{display:flex;flex-wrap:wrap;gap:8px 16px;align-items:center;justify-content:space-between}footer button{background:#f5f1e6;color:#0c2b0f}
@media(max-width:640px){header>div{grid-template-columns:minmax(0,1fr)}}
@media(prefers-reduced-motion:reduce){*{animation:none!important;scroll-behavior:auto!important}}
</style></head><body>
<header class="large"><div><div><h1>__NB__ phrases pour patienter</h1>
<p>CanoPaname en montre une au hasard pendant le chargement, puis une autre toutes les sept secondes.</p>
<p>Une phrase à revoir ? Touche-la dans la liste, puis copie la liste en bas de page.</p></div>
<div id="ecran"><svg viewBox="0 0 108 108" aria-hidden="true"><path fill="#f5f1e6" d="M48,90 L48,66 C38,66 30,62 26,54 C22,52 22,44 24,38 C22,30 28,22 36,22 C38,16 46,12 54,12 C62,12 70,16 72,22 C80,22 86,30 84,38 C86,44 86,52 82,54 C78,62 70,66 60,66 L60,90 Z"/></svg>
<b>CanoPaname</b><div id="phrase"></div><button id="autre">Une autre</button></div></div></header>
<nav class="large" aria-label="Catégories"><div id="liens"></div></nav>
<main class="large" id="liste" style="display:block"></main>
<footer class="large"><div><span id="bilan" role="status"></span><button id="copier">Copier la liste</button></div></footer>
<script id="donnees" type="application/json">__DONNEES__</script>
<script>{
const $=i=>document.getElementById(i),D=JSON.parse($('donnees').textContent),tout=D.flatMap(s=>s.tips);
const esc=s=>s.replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const lien=s=>s.split(/(https?:\/\/[^\s;]+)/).map((m,i)=>i%2?`<a href="${esc(m)}" style="color:var(--vert)">${esc(m)}</a>`:esc(m)).join('');
let marques=new Set();try{marques=new Set(JSON.parse(localStorage.getItem('tips-a-revoir')||'[]'))}catch{}
$('liens').innerHTML=D.map(s=>`<a href="#${s.id}">${esc(s.titre)}</a>`).join('');
$('liste').innerHTML=D.map(s=>`<section id="${s.id}"><h2>${esc(s.titre)}</h2><p>${esc(s.note)}</p><ul>${s.tips.map(t=>
`<li><button data-id="${t.id}">${esc(t.text)}</button><details><summary>Source</summary><p>${lien(t.source)}<br>${t.id}</p></details></li>`).join('')}</ul></section>`).join('');
const boutons=[...document.querySelectorAll('li button')];
const maj=()=>{boutons.forEach(b=>b.setAttribute('aria-pressed',marques.has(b.dataset.id)));const n=marques.size;
$('bilan').textContent=n?`${n} phrase${n>1?'s':''} à revoir`:'Aucune phrase à revoir';$('copier').hidden=!n};
$('liste').onclick=e=>{const b=e.target.closest('li button');if(!b)return;const i=b.dataset.id;marques.has(i)?marques.delete(i):marques.add(i);
try{localStorage.setItem('tips-a-revoir',JSON.stringify([...marques]))}catch{}maj()};
$('copier').onclick=async()=>{const t='Phrases à revoir :\n'+tout.filter(x=>marques.has(x.id)).map(x=>`- ${x.id} : ${x.text.replaceAll('\n',' ')}`).join('\n');
try{await navigator.clipboard.writeText(t);$('bilan').textContent='Liste copiée'}catch{$('bilan').textContent='Copie refusée par le navigateur'}};
let k=-1;const suivante=()=>{let j;do j=Math.floor(Math.random()*tout.length);while(j===k);k=j;$('phrase').textContent=tout[k].text};
$('autre').onclick=suivante;suivante();maj();
}</script></body></html>
"""


def main() -> None:
    source = json.loads(SOURCE.read_text(encoding="utf-8"))
    sources = {t["id"]: t["source"] for t in source["tips"]}
    asset = json.loads((ASSETS_DIR / SORTIE).read_text(encoding="utf-8"))
    ordre_intro = {tid: i for i, tid in enumerate(asset["intro"])}

    sections = []
    for categorie in CATEGORIES:
        tips = [t for t in asset["tips"] if t["category"] == categorie]
        tips.sort(key=lambda t: ordre_intro.get(t["id"], 0))
        for t in tips:
            for cle, valeur in EXEMPLE.items():
                t["text"] = t["text"].replace("{" + cle + "}", valeur)
        titre, note = TITRES[categorie]
        sections.append({
            "id": categorie, "titre": titre, "note": note,
            "tips": [{"id": t["id"], "text": t["text"], "source": sources[t["id"]]} for t in tips],
        })

    donnees = json.dumps(sections, ensure_ascii=False).replace("<", "\\u003c")
    PAGE.write_text(
        GABARIT.replace("__NB__", str(len(asset["tips"]))).replace("__DONNEES__", donnees),
        encoding="utf-8")
    print(f"[ok ] {len(asset['tips'])} phrases → {PAGE.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
