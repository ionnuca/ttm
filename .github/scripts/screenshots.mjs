// Capturi de ecran ale paginilor principale, folosit de workflow-ul "Capturi interfață".
// Utilizare: node screenshots.mjs <director-destinație>
import { chromium } from 'playwright';
import { mkdirSync, readFileSync, unlinkSync } from 'node:fs';

const BASE = process.env.BASE_URL ?? 'http://localhost:8080';
const OUT = process.argv[2] ?? 'screenshots';
mkdirSync(OUT, { recursive: true });

const browser = await chromium.launch();
// O poză de test 64 x 64 (PNG), pentru încărcarea în profil
const PHOTO_PNG = (await (async () => {
  const p = await browser.newPage();
  const data = await p.evaluate(() => {
    const c = document.createElement('canvas'); c.width = 64; c.height = 64;
    const g = c.getContext('2d'); g.fillStyle = '#1676F3'; g.fillRect(0, 0, 64, 64);
    g.fillStyle = '#E23434'; g.beginPath(); g.arc(28, 28, 18, 0, Math.PI * 2); g.fill();
    return c.toDataURL('image/png').split(',')[1];
  });
  await p.close();
  return data;
})());
const failures = [];

async function settle(page) {
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(700);
}

async function shot(page, name) {
  await settle(page);
  await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true });
  console.log(`captură: ${name}`);
}

async function check(description, fn) {
  try {
    await fn();
  } catch (e) {
    failures.push(`${description}: ${e.message}`);
    console.error(`EȘEC ${description}: ${e.message}`);
    if (process.env.GITHUB_ACTIONS) console.log(`::error title=Captură::${description}: ${e.message.replace(/\s+/g, ' ').slice(0, 300)}`);
    await page?.screenshot({ path: `${OUT}/EROARE-${failures.length}.png`, fullPage: true }).catch(() => {});
  }
}

async function login(page, username, password) {
  await page.goto(`${BASE}/login`);
  await settle(page);
  await page.getByLabel(/^(Nume de utilizator|Username|Логин)$/).fill(username);
  await page.getByLabel(/^(Parolă|Password|Пароль)$/).fill(password);
  await page.getByLabel(/^(Parolă|Password|Пароль)$/).press('Enter');
  await page.waitForURL(`${BASE}/`, { timeout: 15000 });
  await settle(page);
}

async function expectText(page, text) {
  await page.getByText(text, { exact: false }).first().waitFor({ timeout: 10000 });
}

/** Etapa aleasă pe comutatorul Grupe | Finale. */
async function expectStage(page, label) {
  await page.locator('.ttm-stage-switch button[aria-pressed="true"]', { hasText: label }).first().waitFor({ timeout: 10000 });
}

async function expectNoText(page, text) {
  const count = await page.getByText(text, { exact: true }).count();
  if (count > 0) throw new Error(`textul „${text}” nu trebuia să apară`);
}

// ---------- Guest, desktop ----------
const desktop = { viewport: { width: 1280, height: 800 }, locale: 'ro-RO' };
let ctx = await browser.newContext(desktop);
let page = await ctx.newPage();
// Iconițele (Safari pe iPhone le cere automat)
{
  const probe = await browser.newContext();
  for (const path of ['/apple-touch-icon-precomposed.png', '/apple-touch-icon.png', '/favicon.ico', '/icons/icon-512.png', '/icons/icon-192.png', '/manifest.json', '/icons/favicon.svg', '/icons/favicon-32.png']) {
    await check(`iconiță ${path}`, async () => {
      const res = await probe.request.get(`${BASE}${path}`, { maxRedirects: 0 });
      const type = res.headers()['content-type'] ?? '';
      if (res.status() !== 200 || !/image|manifest|json/.test(type)) throw new Error(`status ${res.status()}, tip ${type}`);
    });
  }
  await check('iconița de pe ecranul telefonului e emblema aplicației, nu cea implicită Vaadin', async () => {
    const p = await probe.newPage();
    await p.goto(`${BASE}/`);
    const apple = await p.evaluate(() => [...document.querySelectorAll('link[rel="apple-touch-icon"]')].map(l => l.getAttribute('href')));
    if (apple.length !== 1 || apple[0] !== 'apple-touch-icon.png') throw new Error(`apple-touch-icon: ${apple.join(', ')}`);
    const manifest = await (await probe.request.get(`${BASE}/manifest.json`)).json();
    const srcs = manifest.icons.map(i => i.src);
    if (!srcs.every(s => /icons\/icon-(192|512)\.png/.test(s))) throw new Error(`manifest: ${srcs.join(', ')}`);
    await p.close();
  });
  await probe.close();
}

await check('guest: meciurile pe pagini', async () => {
  await page.goto(`${BASE}/meciuri`);
  const pager = page.locator('.ttm-pager');
  await pager.waitFor({ timeout: 10000 });
  await expectText(page, '1–20 din');
  await pager.getByRole('button', { name: 'Pagina 2' }).click();
  await expectText(page, '21–');
  await page.waitForURL(/pagina=2/, { timeout: 10000 });
  await shot(page, '00b-guest-meciuri-pagina-2');
  await page.reload();
  await expectText(page, '21–');
});
await check('guest: pagina principală = turneele', async () => {
  await page.goto(`${BASE}/`);
  await expectText(page, 'Turneul de duminică');
  await shot(page, '00a-guest-acasa-turnee');
  // meciurile sunt în meniu, la /meciuri
  await page.getByRole('link', { name: 'Meciuri' }).first().click();
  await page.waitForURL(/\/meciuri$/, { timeout: 10000 });
  await expectText(page, 'Meciuri');
  await expectText(page, '1–20 din');
  await shot(page, '00-guest-acasa-meciuri');
  await page.goto(`${BASE}/jucatori`);
  await page.getByRole('link', { name: 'TTM – pagina principală' }).click();
  await page.waitForURL(`${BASE}/`, { timeout: 10000 });
  await expectText(page, 'Turneul de duminică');
});
await check('guest: ghidul de utilizare', async () => {
  await page.goto(`${BASE}/`);
  await page.getByText('Ghid de utilizare').first().click();
  await expectText(page, 'Punctele și clasamentul în grupă');
  await expectText(page, 'Ratingul (Elo)');
  await expectText(page, 'raportul seturilor');
  await shot(page, '17-guest-ghid');
});
await check('guest: lista jucătorilor', async () => {
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Clasament jucători');
  await expectText(page, 'Popescu Ion');
  await expectText(page, 'Versiunea ');
  if (!(await page.locator('link[rel="icon"][href*="favicon.svg"]').count())) throw new Error('lipsește <link rel="icon"> spre favicon.svg');
  await expectNoText(page, 'Telefon');
  await expectNoText(page, 'Adaugă jucător');
  await expectText(page, '🥇');
  await expectText(page, 'F2');
  await expectNoText(page, 'Stil de joc');
  await shot(page, '01-guest-jucatori');
});
await check('guest: pagina jucătorului (detalii, statistici, meciuri)', async () => {
  await page.getByText('Popescu Ion').first().click();
  await page.waitForURL(/\/jucator\/\d+/, { timeout: 10000 });
  await expectText(page, 'Butterfly Viscaria');
  await expectText(page, 'Dignics 09C');
  await expectText(page, 'Meciuri jucate');
  await expectText(page, 'Evoluția ratingului');
  await expectText(page, 'Meciuri (');
  await expectNoText(page, 'Alege o poză');
  await shot(page, '01b-guest-jucator');
});
await check('guest: meciurile', async () => {
  await page.goto(`${BASE}/meciuri`);
  await expectText(page, 'Meciuri');
  await page.locator('input[placeholder="Caută după jucător sau turneu"]').fill('Cupa de vară');
  await expectText(page, 'Cupa de vară');
  await shot(page, '15-guest-meciuri');
  await page.locator('input[placeholder="Caută după jucător sau turneu"]').fill('Sârbu');
  await expectText(page, 'Sârbu Cristina');
});
await check('guest: turneu încheiat cu rating', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa de vară').first().click();
  await expectText(page, 'Meciuri jucate: 45 din 45');
  await expectText(page, 'Sub nume: ratingul înainte → după turneu');
  await shot(page, '28-guest-turneu-incheiat-rating');
});
await check('guest: pagina admin redirecționează la login', async () => {
  await page.goto(`${BASE}/utilizatori`);
  await page.waitForURL(/login/, { timeout: 10000 });
  await shot(page, '02-guest-login');
});
await check('guest: înregistrare', async () => {
  await page.goto(`${BASE}/inregistrare`);
  await expectText(page, 'Cont nou');
  await shot(page, '03-guest-inregistrare');
});
await check('guest: lista turneelor', async () => {
  await page.goto(`${BASE}/turnee`);
  await expectText(page, 'Cupa de toamnă');
  await expectText(page, 'Turneul de duminică');
  await shot(page, '20-guest-turnee');
});
await check('guest: turneu în desfășurare (tabel)', async () => {
  await page.getByText('Cupa de toamnă').first().click();
  await expectText(page, 'Tabelul turneului');
  await expectText(page, 'Meciuri jucate: 9 din 15');
  await expectText(page, 'Suma acumulată: 600 lei');
  await expectNoText(page, 'Mă înscriu');
  await shot(page, '21-guest-turneu-tabel');
});
await check('guest: turneu Grupe + finale (etapa 1)', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Liga de iarnă').first().click();
  await expectStage(page, 'Grupe');
  await page.locator('.ttm-stage-chips button[aria-pressed="true"]', { hasText: 'Toate' }).waitFor({ timeout: 10000 });
  await expectText(page, 'G1');
  await expectText(page, 'G3');
  await expectNoText(page, 'Începe etapa 2');
  await shot(page, '29-guest-turneu-grupe');
  // cipul unei grupe arată doar grupa respectivă și se păstrează în adresă
  await page.locator('.ttm-stage-chips button', { hasText: /^G2$/ }).click();
  await settle(page);
  if (await page.locator('h4:visible', { hasText: 'G1' }).count() > 0) throw new Error('G1 nu trebuia să se vadă');
  if (await page.locator('h4:visible', { hasText: 'G2' }).count() === 0) throw new Error('lipsește G2');
  if (!page.url().includes('grupa=2')) throw new Error('grupa aleasă lipsește din adresă: ' + page.url());
  await page.reload();
  await settle(page);
  if (await page.locator('h4:visible', { hasText: 'G1' }).count() > 0) throw new Error('după reîncărcare trebuia să rămână G2');
  await shot(page, '29a-guest-turneu-o-grupa');
  await page.getByRole('button', { name: /^Etapa 2/ }).click();
  await expectText(page, 'Etapa 2 (finale sau tablou eliminatoriu) se alcătuiește după ce se termină grupele');
  await page.getByRole('button', { name: /^Grupe/ }).click();
  await page.locator('.ttm-stage-chips button', { hasText: 'Toate' }).click();
  await settle(page);
});
await ctx.close();

// ---------- Administrator, desktop ----------
ctx = await browser.newContext(desktop);
page = await ctx.newPage();
await check('admin: login și lista jucătorilor', async () => {
  await login(page, 'admin', 'admin12345');
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Telefon');
  await expectText(page, '+373 69 123 456');
  await shot(page, '04-admin-jucatori');
});
await check('admin: dialog adăugare jucător', async () => {
  await page.getByText('Adaugă jucător').click();
  await expectText(page, 'Jucător nou');
  await page.getByRole('dialog').getByText('Creează și cont de utilizator').click();
  await page.getByRole('dialog').getByLabel('Nume de utilizator').waitFor({ timeout: 10000 });
  await page.getByRole('button', { name: 'Salvează' }).click();
  await shot(page, '05-admin-jucator-nou-validare');
  await page.keyboard.press('Escape');
});
await check('admin: dialog editare jucător', async () => {
  await page.getByRole('button', { name: 'Editează Popescu Ion' }).click();
  await expectText(page, 'Editare jucător');
  await shot(page, '06-admin-jucator-editare');
  await page.keyboard.press('Escape');
});
await check('admin: confirmare ștergere', async () => {
  await page.getByRole('button', { name: 'Șterge Sârbu Cristina' }).click();
  await expectText(page, 'Ștergeți jucătorul?');
  await shot(page, '07-admin-jucator-stergere');
  await page.getByRole('button', { name: 'Anulează' }).click();
});
await check('admin: utilizatori', async () => {
  await page.goto(`${BASE}/utilizatori`);
  await expectText(page, 'jucator');
  await shot(page, '08-admin-utilizatori');
});
await check('admin: din utilizatori, numele duce la pagina jucătorului', async () => {
  await page.goto(`${BASE}/utilizatori`);
  await page.getByRole('link', { name: 'Popescu Ion' }).first().click();
  await page.waitForURL(/\/jucator\/\d+/, { timeout: 10000 });
  await expectText(page, 'Meciuri jucate');
  await page.goto(`${BASE}/utilizatori`);
  await expectText(page, 'jucator');
});
await check('telefon: din utilizatori, numele duce la pagina jucătorului', async () => {
  const phone = await browser.newContext({ viewport: { width: 390, height: 844 }, locale: 'ro-RO', isMobile: true, hasTouch: true });
  const p = await phone.newPage();
  await login(p, 'admin', 'admin12345');
  await p.goto(`${BASE}/utilizatori`);
  await p.getByRole('link', { name: 'Popescu Ion' }).first().click();
  await p.waitForURL(/\/jucator\/\d+/, { timeout: 10000 });
  if (await p.getByText('Editare utilizator').isVisible()) throw new Error('s-a deschis și editarea contului');
  await phone.close();
});
await check('admin: seturi de departajare la turneul comercial', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa egalității').first().click();
  await expectText(page, 'Seturi de departajare');
  await expectText(page, '1=');
  await shot(page, '45-admin-departajare');
  // primul set, pe telefon: după salvare pagina rămâne la seturile de departajare
  const phone = await browser.newContext({ viewport: { width: 390, height: 844 }, locale: 'ro-RO', isMobile: true, hasTouch: true });
  const p = await phone.newPage();
  await login(p, 'admin', 'admin12345');
  await p.goto(page.url());
  await expectText(p, 'Seturi de departajare');
  const first = p.getByRole('button', { name: /^Set de departajare/ }).first();
  await first.scrollIntoViewIfNeeded();
  await first.click();
  const dialog = p.getByRole('dialog');
  await dialog.locator('input').nth(0).fill('11');
  await dialog.locator('input').nth(1).fill('10');
  await dialog.getByRole('button', { name: 'Salvează' }).click();
  await expectText(p, 'Scor invalid pentru un set');
  await dialog.locator('input').nth(1).fill('7');
  await dialog.getByRole('button', { name: 'Salvează' }).click();
  await expectText(p, 'Rezultat salvat');
  await p.waitForTimeout(1000);
  const box = await p.getByRole('heading', { name: 'Seturi de departajare' }).boundingBox();
  if (!box || box.y < 0 || box.y > 844) throw new Error(`după salvare pagina nu a rămas la seturile de departajare (y=${box?.y})`);
  await p.screenshot({ path: `${OUT}/47-telefon-dupa-departajare.png` });
  await phone.close();
  await page.reload();
  await settle(page);
  for (let i = 0; i < 2; i++) {
    await page.getByRole('button', { name: /^Set de departajare/ }).nth(1 + i).click();
    await page.getByRole('dialog').locator('input').nth(0).fill('11');
    await page.getByRole('dialog').locator('input').nth(1).fill('6');
    await page.getByRole('dialog').getByRole('button', { name: 'Salvează' }).click();
    await page.getByRole('dialog').waitFor({ state: 'detached', timeout: 10000 });
    await settle(page);
  }
  // turneul nu se încheie singur: organizatorul confirmă
  await expectText(page, 'Toate meciurile s-au jucat');
  await expectNoText(page, 'Încheiat');
  await shot(page, '46a-admin-gata-de-incheiere');
  await page.getByRole('button', { name: 'Încheie turneul' }).last().click();
  await expectText(page, 'Încheiați turneul?');
  await page.getByRole('button', { name: 'Încheie turneul' }).last().click();
  await expectText(page, 'Încheiat');
  await expectText(page, '→'); // ratingul s-a recalculat la încheiere
  await shot(page, '46-admin-departajare-incheiat');
  await page.goto(`${BASE}/utilizatori`);
  await expectText(page, 'jucator');
});
await check('admin: dialog utilizator nou', async () => {
  await page.getByText('Adaugă utilizator').click();
  await expectText(page, 'Utilizator nou');
  await expectText(page, 'Se înscrie la turnee fără confirmare');
  await expectText(page, 'Creează și profil de jucător');
  await page.getByRole('dialog').locator('vaadin-select:visible').first().click();
  await page.getByRole('option', { name: 'Manager de turnee' }).waitFor({ timeout: 10000 });
  await page.keyboard.press('Escape');
  await shot(page, '09-admin-utilizator-nou');
  await page.keyboard.press('Escape');
});
await check('admin: turneu nou (doar nume și dată)', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByRole('button', { name: 'Turneu nou' }).click();
  await expectText(page, 'Numele turneului');
  await expectNoText(page, 'Tipul turneului');
  await shot(page, '22-admin-turneu-nou');
  await page.keyboard.press('Escape');
});
await check('admin: turneu cu înscriere deschisă', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Turneul de duminică').first().click();
  await expectText(page, 'Participanți înscriși (4)');
  await expectText(page, 'Începe turneul');
  await shot(page, '23-admin-turneu-inscriere');
});
await check('admin: configurarea la începerea turneului', async () => {
  await page.getByRole('button', { name: 'Începe turneul' }).click();
  await expectText(page, 'Numărul de etape');
  await expectText(page, 'Tipul etapei 2 (finale Round Robin, tablou olimpic sau cu ramura de jos) îl alegeți după grupe');
  await shot(page, '23a-admin-incepe-turneul-doua-etape');
  await page.getByRole('dialog').getByText('O etapă', { exact: true }).click();
  await expectText(page, 'Tipul turneului');
  await expectText(page, 'se generează 6 meciuri în 3 tururi');
  await page.getByRole('dialog').locator('vaadin-select:visible').filter({ hasText: 'Round robin' }).first().click();
  await page.getByRole('option', { name: 'Eliminare directă (olimpic)' }).click();
  await expectText(page, 'Toți cei 4 jucători intră în tabloul eliminatoriu');
  await shot(page, '23d-admin-incepe-turneul-eliminare');
  await page.getByRole('dialog').locator('vaadin-select:visible').filter({ hasText: 'Eliminare directă' }).first().click();
  await page.getByRole('option', { name: 'Round robin (fiecare cu fiecare)' }).click();
  await expectText(page, 'se generează 6 meciuri în 3 tururi');
  await page.getByText('Turneu comercial (cu taxă de participare și premii)').click();
  await page.getByText('2 câștigători (60% / 40%)').click();
  await page.getByLabel('Taxa de participare').fill('50');
  await expectText(page, 'Suma acumulată: 200 lei');
  await expectText(page, 'locul 2: 100 lei');
  await shot(page, '23b-admin-incepe-turneul');
  await page.getByRole('button', { name: 'Anulează' }).click();
});
await check('admin: configurarea „Grupe + finale”', async () => {
  await page.reload();
  await settle(page);
  await page.getByRole('button', { name: 'Începe turneul' }).click();
  await expectText(page, 'Numărul de etape');
  await expectText(page, 'Numărul de grupe');
  await expectText(page, 'Jucători pe grupă: 2, 2');
  await page.getByText('Turneu comercial (cu taxă de participare și premii)').click();
  await page.getByLabel('Taxa de participare').fill('50');
  await page.getByLabel('Taxa de participare').press('Tab');
  await expectText(page, 'câștigătorul F2 (Tabloului 2): 50 lei');
  await shot(page, '23c-admin-incepe-turneul-grupe');
  await page.getByRole('button', { name: 'Anulează' }).click();
});
await check('admin: aplicația de test din Setări', async () => {
  await page.goto(`${BASE}/setari`);
  await expectText(page, 'Aplicația de test');
  await expectText(page, 'Oprită');
  await page.getByRole('button', { name: 'Pornește' }).click();
  await expectText(page, 'Aplicația de test se pornește');
  await expectText(page, 'Se pornește…');
  await shot(page, '29b-admin-setari-aplicatia-de-test');
  await page.getByRole('button', { name: 'Oprește' }).click();
  await expectText(page, 'Aplicația de test se oprește');
});
await check('admin: dialogul „Începe etapa 2”', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Liga de iarnă').first().click();
  await expectText(page, 'Etapa 1 s-a terminat');
  // o grupă aleasă înainte: după pornire pagina trebuie să treacă oricum la finale
  await page.locator('.ttm-stage-chips button', { hasText: /^G1$/ }).click();
  await settle(page);
  await page.getByRole('button', { name: 'Începe etapa 2' }).click();
  await expectText(page, 'Tipul etapei 2');
  await shot(page, '30a-admin-tipul-etapei-2');
  await page.getByRole('dialog').getByRole('button', { name: 'Continuă' }).click();
  await expectText(page, 'Calificați din fiecare grupă în F1');
  await expectText(page, 'F1 (6 jucători)');
  await expectText(page, 'F2 (3 jucători)');
  await shot(page, '30-admin-incepe-etapa-2');
});
await check('admin: finalele după începerea etapei 2', async () => {
  await page.getByRole('dialog').getByRole('button', { name: 'Începe etapa 2' }).click();
  await expectStage(page, 'Finale');
  await expectText(page, 'F1');
  await expectText(page, 'F2');
  if (!page.url().includes('etapa=2')) throw new Error('după pornire adresa trebuia să indice etapa 2: ' + page.url());
  await expectText(page, 'meciuri sunt preluate din etapa 1');
  await expectNoText(page, 'Completează rezultatele (test)'); // uneltele de test lipsesc în afara aplicației de test
  // premiile se pot modifica și în timpul turneului
  await page.getByRole('button', { name: 'Editează premiile' }).click();
  await expectText(page, 'Sumele se recalculează din participanții de acum');
  await shot(page, '31c-admin-editeaza-premiile');
  await page.getByRole('button', { name: 'Anulează' }).click();
  await shot(page, '31-admin-finale');
});
await check('admin: editarea unei finale', async () => {
  await page.getByRole('button', { name: 'Editează grupa' }).first().click();
  await expectText(page, 'Un jucător scos iese doar din finală');
  await shot(page, '31a-admin-editeaza-finala');
  await page.getByRole('dialog').getByRole('button', { name: 'Adaugă jucători' }).click();
  await expectText(page, 'Grupa va avea');
  await page.getByRole('dialog').getByRole('button', { name: 'Închide' }).click();
});
await check('admin: corectarea unui meci din grupe după etapa 2', async () => {
  await page.getByRole('button', { name: /^Grupe/ }).click();
  await expectStage(page, 'Grupe');
  await expectText(page, 'etapa 2 se va construi din nou');
  await page.getByRole('button', { name: /^Modifică rezultatul/ }).first().click();
  await expectText(page, 'Etapa 2 va fi construită din nou');
  await shot(page, '31b-admin-corectare-grupe-dupa-etapa-2');
  await page.getByRole('button', { name: 'Anulează' }).click();
  await page.getByRole('button', { name: /^Finale/ }).click();
  await expectStage(page, 'Finale');
});
await check('admin: încheierea manuală a turneului', async () => {
  await page.getByRole('button', { name: 'Încheie turneul' }).click();
  await expectText(page, 'Încheiați turneul?');
  await expectText(page, 'rămân nejucate');
  await shot(page, '36-admin-incheie-turneul');
  await page.getByRole('button', { name: 'Încheie turneul' }).last().click();
  await expectText(page, 'Turneu încheiat');
  await expectText(page, 'nejucat');
  await shot(page, '37-admin-turneu-incheiat-manual');
});
await check('admin: „Grupe + eliminare” — tabloul cu ramura de jos', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa eliminatorie').first().click();
  await expectText(page, 'Etapa 1 s-a terminat');
  await page.getByRole('button', { name: 'Începe etapa 2' }).click();
  await page.getByRole('dialog').getByText('Tablou eliminatoriu cu ramura de jos (dublă eliminare)').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Continuă' }).click();
  await expectText(page, 'Calificați din fiecare grupă în Tabloul 1');
  await page.getByRole('dialog').getByText('Olimpic cu ramura de jos: învinșii joacă în ramura de jos pentru locul 3').click();
  await expectText(page, 'În Tabloul 1 intră 4 jucători');
  await expectText(page, 'Ceilalți 4 jucători joacă Tabloul 2');
  await expectText(page, 'finala ramurii de jos decide locurile 3 și 4');
  await shot(page, '38-admin-incepe-tablou');
  await page.getByRole('dialog').getByRole('button', { name: 'Începe etapa 2' }).click();
  await expectText(page, 'Etapa 2 — Tabloul 1');
  await expectText(page, 'Etapa 2 — Tabloul 2');
  await expectText(page, 'Tabloul principal');
  await expectText(page, 'Ramura de jos (pentru locul 3)');
  await expectText(page, 'Finala ramurii de jos (locul 3)');
  await expectText(page, 'Semifinale');
  await shot(page, '39-admin-tablou-eliminatoriu');
  // tabloul desenat: meciurile se deschid cu un clic
  if (await page.locator('.ttm-bracket').count() < 2) throw new Error('lipsește tabloul desenat');
  await page.locator('.ttm-bracket-match.clickable').first().click();
  await expectText(page, 'Rezultatul meciului');
  await shot(page, '39b-admin-tablou-clic-meci');
  await page.getByRole('dialog').getByRole('button', { name: 'Anulează' }).click();
  await page.getByText('Listă de meciuri').click();
  await settle(page);
  if (await page.locator('.ttm-bracket').count() > 0) throw new Error('tabloul desenat nu trebuia să apară în modul listă');
  await shot(page, '39c-admin-tablou-lista');
  // al treilea tab: doar clasamentul tablourilor
  await page.getByRole('tab', { name: 'Clasament' }).click();
  await settle(page);
  if (await page.locator('.ttm-bracket').count() > 0) throw new Error('tabloul desenat nu trebuia să apară la Clasament');
  await expectText(page, 'Locurile se completează pe măsură ce se decid în tablou');
  // toți jucătorii tablourilor, cu ratingul: 4 + 4 rânduri
  if (await page.locator('vaadin-grid:visible').count() < 2) throw new Error('lipsește tabelul clasamentului');
  await shot(page, '39d-admin-tablou-clasament');
  // la redeschiderea turneului se pornește din nou de la tabloul desenat
  await page.reload();
  await settle(page);
  if (await page.locator('.ttm-bracket').count() < 2) throw new Error('la redeschidere trebuia să apară tabloul desenat');
  await page.getByText('Tablou grafic').click();
  await settle(page);
});
await check('admin: setări și backup', async () => {
  await page.goto(`${BASE}/setari`);
  await expectText(page, 'Backup bază de date');
  await shot(page, '38-admin-setari');
  const [download] = await Promise.all([
    page.waitForEvent('download', { timeout: 20000 }),
    page.getByRole('button', { name: 'Descarcă backup-ul' }).click(),
  ]);
  const name = download.suggestedFilename();
  if (!/^ttm-backup-\d{4}-\d{2}-\d{2}-\d{6}\.sql$/.test(name)) throw new Error(`nume neașteptat: ${name}`);
  const file = `${OUT}/${name}`;
  await download.saveAs(file);
  const content = readFileSync(file, 'utf8');
  for (const part of ['-- TTM – backup', 'COPY public."player"', 'COPY public."tournament_match"', 'COMMIT;']) {
    if (!content.includes(part)) throw new Error(`backup-ul nu conține ${part}`);
  }
  unlinkSync(file);
});
await ctx.close();

// ---------- Utilizator logat, desktop ----------
ctx = await browser.newContext(desktop);
page = await ctx.newPage();
await check('utilizator: lista fără telefon', async () => {
  await login(page, 'jucator', 'jucator123');
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Profilul meu');
  await expectNoText(page, 'Telefon');
  await expectNoText(page, 'Utilizatori');
  await shot(page, '10-utilizator-jucatori');
});
await check('utilizator: poza de profil', async () => {
  await page.goto(`${BASE}/profil`);
  await page.locator('vaadin-upload input[type=file]').setInputFiles({
    name: 'poza.png', mimeType: 'image/png', buffer: Buffer.from(PHOTO_PNG, 'base64') });
  await expectText(page, 'Poza a fost salvată');
  await page.waitForFunction(() => [...document.querySelectorAll('vaadin-avatar')]
    .some(a => String(a.img || a.getAttribute('img') || '').includes('foto/jucator/')), null, { timeout: 10000 });
  await expectText(page, 'Șterge poza');
});
await check('utilizator: poză mare (ca de pe telefon, peste 1 MB)', async () => {
  const big = await page.evaluate(() => {
    const c = document.createElement('canvas'); c.width = 1400; c.height = 1050;
    const g = c.getContext('2d'); const img = g.createImageData(c.width, c.height);
    for (let i = 0; i < img.data.length; i++) img.data[i] = (i % 4 === 3) ? 255 : Math.floor(Math.random() * 256);
    g.putImageData(img, 0, 0);
    return c.toDataURL('image/png').split(',')[1];
  });
  const buffer = Buffer.from(big, 'base64');
  if (buffer.length < 1_500_000) throw new Error(`poza de test e prea mică: ${buffer.length} octeți`);
  await page.getByText('Poza a fost salvată').first().waitFor({ state: 'hidden', timeout: 15000 }).catch(() => {});
  await page.locator('vaadin-upload input[type=file]').setInputFiles({ name: 'telefon.png', mimeType: 'image/png', buffer });
  await expectText(page, 'Poza a fost salvată');
});
await check('utilizator: poza se deschide mărită', async () => {
  await page.goto(`${BASE}/profil`);
  await page.getByText('Pagina mea de jucător').click();
  await page.waitForURL(/\/jucator\/\d+/, { timeout: 10000 });
  await page.locator('vaadin-avatar[title="Vezi poza mărită"]').first().click();
  const img = page.locator('vaadin-dialog-overlay img, img[alt^="Poza lui"]').first();
  await img.waitFor({ timeout: 10000 });
  await page.waitForFunction(() => {
    const i = document.querySelector('img[alt^="Poza lui"]');
    return i && i.complete && i.naturalWidth > 0;
  }, null, { timeout: 10000 });
  const width = await page.evaluate(() => document.querySelector('img[alt^="Poza lui"]').naturalWidth);
  if (width < 1000) throw new Error(`poza mărită are doar ${width} px lățime`);
  await shot(page, '39-utilizator-poza-marita');
  await page.keyboard.press('Escape');
});
await check('utilizator: profil', async () => {
  await page.goto(`${BASE}/profil`);
  await expectText(page, 'Date personale');
  await expectText(page, 'Echipament');
  await expectText(page, 'Mâna de joc');
  await expectText(page, 'Evoluția ratingului');
  await expectText(page, 'Cupa de vară');
  await shot(page, '11-utilizator-profil');
});
await check('utilizator: introduce un rezultat', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa de toamnă').first().click();
  await expectText(page, 'Tabelul turneului');
  await page.getByRole('button', { name: /^Introdu rezultatul/ }).first().click();
  await expectText(page, 'Rezultatul meciului');
  await page.getByRole('button', { name: '3:1', exact: true }).click();
  await shot(page, '24-utilizator-dialog-rezultat');
  await page.getByRole('button', { name: 'Salvează' }).click();
  await expectText(page, 'Meciuri jucate: 10 din 15');
  await shot(page, '25-utilizator-turneu-dupa-rezultat');
});
await check('utilizator: cere înscrierea la turneu (așteaptă confirmarea)', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Turneul de duminică').first().click();
  await page.getByRole('button', { name: 'Mă înscriu' }).click();
  await expectText(page, 'Cererea de înscriere așteaptă confirmarea organizatorului');
  await expectText(page, 'Participanți înscriși (4)');
  await expectText(page, 'Retrag cererea');
  await shot(page, '26-utilizator-inscris');
});
await ctx.close();

// ---------- Manager de turnee, desktop ----------
ctx = await browser.newContext(desktop);
page = await ctx.newPage();
await check('manager: fără Utilizatori și fără telefoane', async () => {
  await login(page, 'manager', 'manager123');
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Manager de turnee');
  await expectNoText(page, 'Utilizatori');
  await expectNoText(page, 'Telefon');
  await shot(page, '33-manager-jucatori');
});
await check('manager: adaugă un jucător nou', async () => {
  await page.getByRole('button', { name: 'Adaugă jucător' }).click();
  await expectText(page, 'Jucător nou');
  const dialog = page.getByRole('dialog');
  if (await dialog.getByLabel('Telefon').count() > 0 && await dialog.getByLabel('Telefon').isVisible()) {
    throw new Error('managerul nu trebuie să vadă câmpul Telefon');
  }
  await dialog.getByLabel('Nume', { exact: true }).fill('Grosu');
  await dialog.getByLabel('Prenume').fill('Iulian');
  await dialog.getByText('Atac', { exact: true }).click();
  await shot(page, '33b-manager-jucator-nou');
  await dialog.getByRole('button', { name: 'Salvează' }).click();
  await expectText(page, 'Grosu Iulian');
  await expectNoText(page, 'Editează Grosu Iulian');
});
await check('manager: poate crea turnee', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByRole('button', { name: 'Turneu nou' }).click();
  await expectText(page, 'Numele turneului');
  await shot(page, '34-manager-turneu-nou');
  await page.keyboard.press('Escape');
});
await check('manager: notificarea cererii și confirmarea înscrierii', async () => {
  await page.goto(`${BASE}/turnee`);
  await expectText(page, '(+1 cereri)');
  await page.getByRole('button', { name: 'Notificări' }).click();
  await expectText(page, 'a cerut înscrierea la turneul „Turneul de duminică”');
  await shot(page, '48-manager-notificari');
  // linkul din notificare deschide turneul și închide lista
  await page.getByRole('dialog').getByRole('link', { name: 'Deschide turneul' }).first().click();
  await page.waitForURL(/\/turneu\/\d+/, { timeout: 10000 });
  await page.getByRole('dialog').waitFor({ state: 'detached', timeout: 10000 });
  await expectText(page, 'Cereri de înscriere (1)');
  await expectText(page, 'Începe turneul');
  await expectText(page, 'Adaugă jucători');
  await shot(page, '35-manager-turneu-inscriere');
  await page.getByRole('button', { name: 'Confirmă' }).click();
  await expectText(page, 'Participanți înscriși (5)');
  await expectNoText(page, 'Cereri de înscriere');
});
await check('manager: înscrierea mai multor jucători deodată', async () => {
  await page.getByRole('button', { name: 'Adaugă jucători' }).click();
  const dialog = page.getByRole('dialog');
  await expectText(page, 'jucători neînscriși · după rating');
  await expectText(page, 'Turneul va avea 5 participanți');
  const rows = dialog.locator('.ttm-add-player');
  await rows.nth(0).click();
  await rows.nth(1).click();
  await expectText(page, '2 jucători selectați');
  await expectText(page, 'Turneul va avea 7 participanți');
  await shot(page, '35b-manager-adauga-jucatori');
  await dialog.getByRole('button', { name: 'Adaugă 2 jucători' }).click();
  await expectText(page, 'Au fost înscriși 2 jucători');
  await expectText(page, 'Participanți înscriși (7)');
  // pe calculator panoul cu acțiuni stă în dreapta listei de participanți
  const side = await page.evaluate(() => {
    const panel = document.querySelector('.ttm-reg-panel')?.getBoundingClientRect();
    const list = document.querySelector('.ttm-reg-main')?.getBoundingClientRect();
    return panel && list ? panel.left > list.right - 1 : false;
  });
  if (!side) throw new Error('panoul cu acțiuni trebuia să fie în dreapta listei');
  await shot(page, '24b-admin-inscriere-panou');
});
await check('utilizator: vede notificarea confirmării', async () => {
  const c = await browser.newContext(desktop);
  const p = await c.newPage();
  await login(p, 'jucator', 'jucator123');
  const bell = p.getByRole('button', { name: 'Notificări' });
  await bell.waitFor({ timeout: 10000 });
  await bell.click();
  await expectText(p, 'Înscrierea la turneul „Turneul de duminică” a fost confirmată');
  await shot(p, '49-utilizator-notificare-confirmare');
  // pe telefon fereastra încape: butonul de ștergere e vizibil pe ecran
  await p.setViewportSize({ width: 390, height: 844 });
  await p.waitForTimeout(500);
  const del = await p.getByRole('button', { name: 'Șterge notificarea' }).first().boundingBox();
  if (!del || del.x < 0 || del.x + del.width > 390) throw new Error(`butonul × nu e pe ecran (x=${del?.x})`);
  await p.screenshot({ path: `${OUT}/50-telefon-notificari.png` });
  await p.getByRole('button', { name: 'Șterge notificarea' }).first().click();
  await expectText(p, 'Nu aveți notificări.');
  await c.close();
});
await check('manager: pagina Utilizatori e interzisă', async () => {
  await page.goto(`${BASE}/utilizatori`);
  await settle(page);
  await expectNoText(page, 'Adaugă utilizator');
});
await ctx.close();

// ---------- Telefon ----------
const phone = { viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, locale: 'ro-RO' };
ctx = await browser.newContext(phone);
page = await ctx.newPage();
await check('telefon: guest', async () => {
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Clasament jucători');
  // coloana „V / Î” încape întreagă (fără „…”)
  const cut = await page.evaluate(() => {
    const grid = document.querySelector('vaadin-grid');
    return [...grid.querySelectorAll('vaadin-grid-cell-content')]
      .filter(c => /^\d+ \/ \d+$/.test(c.textContent.trim()))
      .filter(c => c.scrollWidth > c.clientWidth + 1).map(c => c.textContent.trim());
  });
  if (cut.length) throw new Error('victorii/înfrângeri tăiate: ' + cut.slice(0, 3).join(', '));
  await expectText(page, '🥇 1');
  await shot(page, '12-telefon-guest-jucatori');
});
await check('telefon: turneu la înscriere', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Turneul de duminică').first().click();
  await expectText(page, 'Participanți înscriși');
  // pe telefon panoul cu starea și acțiunile stă deasupra listei
  const above = await page.evaluate(() => {
    const panel = document.querySelector('.ttm-reg-panel')?.getBoundingClientRect();
    const list = document.querySelector('.ttm-reg-main')?.getBoundingClientRect();
    return panel && list ? panel.bottom <= list.top + 1 : false;
  });
  if (!above) throw new Error('pe telefon panoul trebuia să fie deasupra listei');
  await shot(page, '27a-telefon-inscriere');
});
await check('telefon: turneu', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa de toamnă').first().click();
  await expectText(page, 'Tabelul turneului');
  await shot(page, '27-telefon-turneu');
});
await check('telefon: turneu cu finale', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Liga de iarnă').first().click();
  await expectText(page, 'F1');
  await shot(page, '32-telefon-finale');
  await page.locator('.ttm-stage-chips button', { hasText: 'F1' }).click();
  await settle(page);
  await shot(page, '32a-telefon-o-finala');
  await page.getByRole('button', { name: /^Grupe/ }).click();
  await settle(page);
  await shot(page, '32b-telefon-grupe');
});
await check('telefon: adăugarea jucătorilor', async () => {
  const pc = await browser.newContext(phone);
  const pp = await pc.newPage();
  await login(pp, 'manager', 'manager123');
  await pp.goto(`${BASE}/turnee`);
  await pp.getByText('Turneul de duminică').first().click();
  await pp.getByRole('button', { name: 'Adaugă jucători' }).click();
  await pp.getByRole('dialog').locator('.ttm-add-player').first().click();
  await expectText(pp, '1 jucător selectat');
  await shot(pp, '35c-telefon-adauga-jucatori');
  await pc.close();
});
await check('telefon: tablou eliminatoriu', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa eliminatorie').first().click();
  await expectText(page, 'Etapa 2 — Tabloul 1');
  await page.getByText('Tabloul principal').first().scrollIntoViewIfNeeded();
  await shot(page, '40-telefon-tablou');
});
await check('telefon: admin', async () => {
  await login(page, 'admin', 'admin12345');
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Clasament jucători');
  await shot(page, '13-telefon-admin-jucatori');
});
await check('telefon: admin atinge un jucător', async () => {
  await page.getByText('Rusu Mihai').first().click();
  await page.waitForURL(/\/jucator\/\d+/, { timeout: 10000 });
  await expectText(page, 'Meciuri jucate');
  await shot(page, '13b-telefon-jucator');
  await page.getByRole('button', { name: 'Editează' }).click();
  await expectText(page, 'Editare jucător');
  await shot(page, '13c-telefon-admin-editare');
  await page.keyboard.press('Escape');
});
await check('telefon: după salvarea scorului pagina rămâne la meci', async () => {
  await page.goto(`${BASE}/turnee`);
  await page.getByText('Cupa de toamnă').first().click();
  await expectText(page, 'Tabelul turneului');
  const enter = page.getByRole('button', { name: /^Introdu rezultatul/ }).last();
  await enter.scrollIntoViewIfNeeded();
  await enter.click();
  await expectText(page, 'Rezultatul meciului');
  await page.getByRole('button', { name: '3:1', exact: true }).click();
  await page.getByRole('button', { name: 'Salvează' }).click();
  await expectText(page, 'Rezultat salvat');
  await page.waitForTimeout(1000);
  const title = await page.locator('h2').first().boundingBox();
  if (!title || title.y >= 0) throw new Error('pagina a sărit la începutul turneului');
  await page.screenshot({ path: `${OUT}/18-telefon-dupa-scor.png` });
});
await check('telefon: meciuri', async () => {
  await page.goto(`${BASE}/meciuri`);
  await page.getByRole('heading', { name: 'Meciuri' }).waitFor({ timeout: 10000 });
  await page.locator('.ttm-pager').scrollIntoViewIfNeeded();
  await shot(page, '16-telefon-meciuri');
});
await check('telefon: admin utilizatori', async () => {
  await page.goto(`${BASE}/utilizatori`);
  await expectText(page, 'jucator');
  await shot(page, '14-telefon-admin-utilizatori');
});
await ctx.close();

// ---------- Limba interfeței ----------
async function chooseLanguage(page, code) {
  await page.locator('[slot^="navbar"] vaadin-select').first().click();
  await Promise.all([
    page.waitForEvent('load', { timeout: 15000 }),
    page.locator('vaadin-select-item', { hasText: code }).first().click(),
  ]);
  await settle(page);
}
ctx = await browser.newContext(desktop);
page = await ctx.newPage();
await check('limba: vizitatorul trece pe rusă', async () => {
  await page.goto(`${BASE}/meciuri`);
  await expectText(page, 'Meciuri');
  await chooseLanguage(page, 'RU');
  await expectText(page, 'Матчи');
  await expectText(page, 'Настольный теннис');
  await shot(page, '40-limba-ru-meciuri');
  await page.goto(`${BASE}/jucatori`);
  await expectText(page, 'Рейтинг игроков');
  await shot(page, '41-limba-ru-jucatori');
  await page.goto(`${BASE}/ajutor`);
  await expectText(page, 'Рейтинг (Эло)');
  await shot(page, '42-limba-ru-ghid');
});
await check('limba: vizitatorul trece pe engleză', async () => {
  await chooseLanguage(page, 'EN');
  await expectText(page, 'Rating (Elo)');
  await page.goto(`${BASE}/turnee`);
  await expectText(page, 'Tournaments');
  await page.getByText('Liga de iarnă').first().click();
  await expectText(page, 'F1');
  await shot(page, '43-limba-en-turneu');
});
await check('limba: utilizatorul o salvează în cont', async () => {
  await login(page, 'jucator', 'jucator123');
  await page.goto(`${BASE}/profil`);
  // limba contului (română) are prioritate față de cookie
  await expectText(page, 'Limba interfeței');
  await page.locator('vaadin-select').filter({ hasText: 'Limba interfeței' }).click();
  await Promise.all([
    page.waitForEvent('load', { timeout: 15000 }),
    page.locator('vaadin-select-item', { hasText: 'English' }).first().click(),
  ]);
  await settle(page);
  await expectText(page, 'My profile');
  await shot(page, '44-limba-en-profil');
  await ctx.close();
  // alt browser, fără cookie: după autentificare limba vine din cont
  ctx = await browser.newContext(desktop);
  page = await ctx.newPage();
  await page.goto(`${BASE}/meciuri`);
  await expectText(page, 'Meciuri');
  await login(page, 'jucator', 'jucator123');
  await page.goto(`${BASE}/meciuri`);
  await expectText(page, 'Matches');
  await chooseLanguage(page, 'RO');
  await expectText(page, 'Meciuri');
});
await ctx.close();

// ---------- Autentificarea se păstrează (cookie „ține-mă minte”) ----------
await check('autentificarea rămâne după închiderea sesiunii; Ieșire o șterge', async () => {
  const c = await browser.newContext(desktop);
  const p = await c.newPage();
  await login(p, 'jucator', 'jucator123');
  const cookies = await c.cookies();
  if (!cookies.some(k => k.name === 'ttm-remember' && k.expires > Date.now() / 1000 + 20 * 86400)) {
    throw new Error('lipsește cookie-ul ttm-remember valabil cel puțin 20 de zile');
  }
  // ca după închiderea aplicației: dispare cookie-ul de sesiune, rămâne doar ttm-remember
  await c.clearCookies();
  await c.addCookies(cookies.filter(k => k.name === 'ttm-remember'));
  await p.goto(`${BASE}/profil`);
  await settle(p);
  await expectText(p, 'Profilul meu');
  await p.getByRole('button', { name: 'Ieșire' }).click();
  await p.waitForTimeout(2000);
  await p.goto(`${BASE}/`);
  await settle(p);
  await p.getByRole('button', { name: 'Autentificare' }).waitFor({ timeout: 10000 });
  if ((await c.cookies()).some(k => k.name === 'ttm-remember' && k.value)) throw new Error('cookie-ul ttm-remember a rămas după Ieșire');
  await c.close();
});

// ---------- iPhone, aplicația de pe ecranul principal: tras în jos = reîncărcare ----------
await check('iPhone (aplicație): tras în jos reîncarcă pagina', async () => {
  const ios = await browser.newContext({ viewport: { width: 390, height: 844 }, locale: 'ro-RO', isMobile: true, hasTouch: true });
  await ios.addInitScript(() => Object.defineProperty(window.navigator, 'standalone', { get: () => true }));
  const p = await ios.newPage();
  await p.goto(`${BASE}/turnee`);
  await settle(p);
  await p.evaluate(() => { window.__ttmMarker = 1; });
  const pull = async (from, to) => p.evaluate(([y0, y1]) => {
    const target = document.elementFromPoint(200, y0);
    const touch = y => new Touch({ identifier: 1, target, clientX: 200, clientY: y });
    target.dispatchEvent(new TouchEvent('touchstart', { touches: [touch(y0)], bubbles: true, composed: true }));
    for (let y = y0; y <= y1; y += 20) {
      target.dispatchEvent(new TouchEvent('touchmove', { touches: [touch(y)], bubbles: true, composed: true }));
    }
    target.dispatchEvent(new TouchEvent('touchend', { touches: [], bubbles: true, composed: true }));
  }, [from, to]);
  // tras puțin: nu se reîncarcă
  await pull(200, 260);
  await p.waitForTimeout(1000);
  if (await p.evaluate(() => window.__ttmMarker) !== 1) throw new Error('s-a reîncărcat la o tragere scurtă');
  // tras suficient: se reîncarcă
  await Promise.all([p.waitForEvent('load', { timeout: 15000 }), pull(200, 400)]);
  await settle(p);
  if (await p.evaluate(() => window.__ttmMarker) === 1) throw new Error('pagina nu s-a reîncărcat');
  await ios.close();
});

await browser.close();

if (failures.length) {
  console.error(`\n${failures.length} verificări eșuate:\n- ${failures.join('\n- ')}`);
  process.exit(1);
}
console.log('\nToate verificările au trecut.');
