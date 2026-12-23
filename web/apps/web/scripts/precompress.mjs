#!/usr/bin/env node
// Leaves a Brotli copy (`x.js.br`) beside each script and stylesheet in
// dist/assets, which server.mjs sends to browsers that take it. Done at build
// time because the best level is slow: seconds of CPU a small home server would
// otherwise spend on every start. Only /assets/: its files never change once
// built, while the container rewrites index.html and config.js.
//
// Usage: node scripts/precompress.mjs [distDir]   (run after `vite build`)
import { readdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { promisify } from "node:util";
import { brotliCompress } from "node:zlib";

const compress = promisify(brotliCompress);

/** As server.mjs's gzip: below about a packet there is nothing to win. */
const THRESHOLD_BYTES = 1024;

export const precompress = async (distDir) => {
  const assets = path.join(distDir, "assets");
  const sizes = await Promise.all(
    (await readdir(assets))
      .filter((name) => /\.(js|css)$/.test(name))
      .map(async (name) => {
        const body = await readFile(path.join(assets, name));
        if (body.length < THRESHOLD_BYTES) return null;
        // Node's default is the highest quality.
        const small = await compress(body);
        await writeFile(path.join(assets, `${name}.br`), small);
        return [body.length, small.length];
      })
  );
  const done = sizes.filter(Boolean);
  const total = (i) => done.reduce((sum, pair) => sum + pair[i], 0);
  return { files: done.length, from: total(0), to: total(1) };
};

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  const { files, from, to } = await precompress(path.resolve(process.argv[2] ?? "dist"));
  console.log(`precompress: ${files} files, ${Math.round(from / 1024)} kB to ${Math.round(to / 1024)} kB with Brotli`);
}
