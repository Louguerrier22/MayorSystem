import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { test } from 'node:test';

const modrinthPage = 'https://modrinth.com/plugin/mayorsystem/version/QvqPHEQk';
const modrinthJar = 'https://cdn.modrinth.com/data/NTHJ6znL/versions/QvqPHEQk/MayorSystem-1.2.0.jar';
const mavenApiJar = 'https://repo1.maven.org/maven2/io/github/louguerrier22/mayorsystem-api/1.1.5/mayorsystem-api-1.1.5.jar';

function githubRelease(version) {
  const url = 'https://github.com/Louguerrier22/MayorSystem/releases';
  return {
    tag_name: `v${version}`,
    html_url: `${url}/tag/v${version}`,
    draft: false,
    prerelease: false,
    assets: [`MayorSystem-${version}.jar`, `MayorSystem-${version}-api.jar`].map((name) => ({
      name,
      browser_download_url: `${url}/download/v${version}/${name}`,
    })),
  };
}

const modrinthRelease = {
  id: 'QvqPHEQk',
  version_number: '1.2.0',
  version_type: 'release',
  status: 'listed',
  loaders: ['paper'],
  files: [{ filename: 'MayorSystem-1.2.0.jar', url: modrinthJar, primary: true }],
};

async function generate(t, github, modrinth) {
  const root = await mkdtemp(path.join(tmpdir(), 'mayorsystem-release-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  await mkdir(path.join(root, 'scripts'));
  await mkdir(path.join(root, 'src', 'data'), { recursive: true });
  const generator = path.join(root, 'scripts', 'generate-release-data.mjs');
  await copyFile(new URL('./generate-release-data.mjs', import.meta.url), generator);
  await copyFile(new URL('../src/data/project.json', import.meta.url), path.join(root, 'src', 'data', 'project.json'));

  t.mock.method(globalThis, 'fetch', async (input) => {
    const { hostname, pathname } = new URL(input);
    if (hostname === 'api.github.com' && pathname === '/repos/Louguerrier22/MayorSystem/releases' && github) {
      return Response.json(Array.isArray(github) ? github : [github]);
    }
    if (hostname === 'api.modrinth.com' && modrinth) return Response.json(modrinth);
    throw new Error(`No fixture for ${hostname}`);
  });

  await import(pathToFileURL(generator).href);
  return JSON.parse(await readFile(path.join(root, 'src', 'data', 'generated-release.json'), 'utf8'));
}

test('downloads the newer listed stable Paper release and keeps the GitHub API link', async (t) => {
  const github = githubRelease('1.1.10');
  const release = await generate(t, github, [
    { ...modrinthRelease, id: 'Unlisted', version_number: '1.2.1', status: 'unlisted' },
    { ...modrinthRelease, id: 'BetaOnly', version_number: '1.2.2', version_type: 'beta' },
    { ...modrinthRelease, id: 'FabricV1', version_number: '1.2.3', loaders: ['fabric'] },
    modrinthRelease,
  ]);
  assert.equal(release.version, '1.2.0');
  assert.equal(release.releaseUrl, modrinthPage);
  assert.equal(release.pluginJarUrl, modrinthJar);
  assert.equal(release.apiJarUrl, github.assets[1].browser_download_url);
});

test('downloads GitHub when its stable plugin release has the higher numeric version', async (t) => {
  const github = githubRelease('1.10.0');
  const release = await generate(t, github, [modrinthRelease]);
  assert.equal(release.version, '1.10.0');
  assert.equal(release.pluginJarUrl, github.assets[0].browser_download_url);
});

test('keeps the verified Modrinth fallback when the live channels are unavailable or older', async (t) => {
  for (const github of [null, githubRelease('1.1.10')]) {
    const release = await generate(t, github, null);
    assert.equal(release.version, '1.2.0');
    assert.equal(release.releaseUrl, modrinthPage);
    assert.equal(release.pluginJarUrl, modrinthJar);
    assert.equal(release.apiJarUrl, github?.assets[1].browser_download_url ?? mavenApiJar);
  }
});

test('an API-only release does not hide a newer stable plugin from GitHub', async (t) => {
  const api = githubRelease('1.3.1');
  api.assets.shift();
  const plugin = githubRelease('1.3.0');
  const draft = { ...githubRelease('1.4.0'), draft: true };
  const release = await generate(t, [draft, api, plugin], [modrinthRelease]);
  assert.equal(release.version, '1.3.0');
  assert.equal(release.pluginJarUrl, plugin.assets[0].browser_download_url);
  assert.equal(release.apiJarUrl, api.assets[0].browser_download_url);
});
