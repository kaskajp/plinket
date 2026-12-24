import { createHash } from 'node:crypto';

const pageSize = 100;
const screenshotTag = 'plinket-screenshots';
const labels = ['app: Plinket', 'feedback'];

function issueBody(report, marker, screenshots) {
  // Indent every line so report text cannot embed images, mentions or issue references.
  const text = [
    report.title, '', report.details, '',
    `App: ${report.appVersion}`, `OS: ${report.osVersion}`, `Locale: ${report.locale}`,
  ].join('\n').replace(/\r\n?/g, '\n').split('\n').map(line => '    ' + line).join('\n');
  return [marker, text, ...screenshots].join('\n\n');
}

export class GitHubRelay {
  constructor({ repository, token, fetcher = fetch }) {
    if (!/^[\w-]+\/[\w.-]+$/.test(repository) || !token) throw new Error('Invalid GitHub configuration');
    this.repository = repository;
    this.token = token;
    this.fetcher = fetcher;
    this.pending = new Map();
  }

  async submit(report) {
    const id = report.id;
    if (this.pending.has(id)) return this.pending.get(id);
    const task = this.createReport(report);
    this.pending.set(id, task);
    try {
      await task;
    } finally {
      this.pending.delete(id);
    }
  }

  async request(path, body) {
    const upload = Buffer.isBuffer(body);
    const host = upload ? 'uploads.github.com' : 'api.github.com';
    const response = await this.fetcher(`https://${host}/repos/${this.repository}${path}`, {
      method: body ? 'POST' : 'GET',
      headers: {
        Authorization: `Bearer ${this.token}`,
        Accept: 'application/vnd.github+json',
        'User-Agent': 'Plinket-feedback',
        'Content-Type': upload ? 'image/jpeg' : 'application/json',
      },
      body: upload ? body : JSON.stringify(body),
      redirect: 'error',
      signal: AbortSignal.timeout(15_000),
    });
    if (!response.ok) throw new Error(`GitHub returned ${response.status}`);
    return response.json();
  }

  async checkInbox() {
    const repo = await this.request('');
    if (repo.full_name !== this.repository || repo.private !== true || repo.visibility !== 'private'
        || repo.has_issues !== true || repo.archived !== false || repo.disabled !== false) {
      throw new Error('A private, active GitHub inbox is required');
    }
  }

  async exists(marker) {
    // Listing includes closed reports immediately, without waiting for GitHub search indexing.
    for (let page = 1; ; page++) {
      const issues = await this.request(`/issues?state=all&per_page=${pageSize}&page=${page}`);
      if (!Array.isArray(issues)) throw new Error('Invalid issue list');
      if (issues.some(issue => !issue.pull_request && issue.body?.startsWith(marker))) return true;
      if (issues.length < pageSize) return false;
    }
  }

  async screenshots(report) {
    if (!report.screenshots.length) return [];
    const release = await this.request('/releases/tags/' + screenshotTag);
    if (!Number.isSafeInteger(release.id) || release.tag_name !== screenshotTag || release.prerelease !== true
        || release.draft !== false || !Array.isArray(release.assets)) throw new Error('Screenshot storage unavailable');
    const links = [];
    for (const [index, bytes] of report.screenshots.entries()) {
      const hash = createHash('sha256').update(bytes).digest('hex');
      const name = `${report.id}-${index + 1}-${hash}.jpg`;
      const asset = release.assets.find(item => item.name === name)
        ?? await this.request(`/releases/${release.id}/assets?name=${name}`, bytes);
      if (asset.name !== name || asset.state !== 'uploaded' || asset.size !== bytes.length
          || asset.digest !== 'sha256:' + hash) throw new Error('Screenshot not confirmed');
      links.push(`[Screenshot ${index + 1}](https://github.com/${this.repository}/releases/download/${screenshotTag}/${name})`);
    }
    return links;
  }

  async createReport(report) {
    const marker = `<!-- plinket-in-app:${report.id} -->`;
    await this.checkInbox();
    if (await this.exists(marker)) return;
    const screenshots = await this.screenshots(report);
    const issue = {
      title: `[Plinket] In-app feedback · ${report.platform} · ${report.id.slice(0, 8)}`,
      body: issueBody(report, marker, screenshots),
      labels,
    };
    try {
      const created = await this.request('/issues', issue);
      if (!created.number || !created.body?.startsWith(marker)) throw new Error('Issue creation not confirmed');
    } catch (error) {
      // The write may have succeeded even if its response was lost.
      if (await this.exists(marker)) return;
      throw error;
    }
  }
}
