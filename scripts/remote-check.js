function createCheck(env = process.env, request = fetch) {
  const url = env.TENCENT_API_URL?.trim();
  const token = env.KANKAN_PROBE_TOKEN?.trim();
  if (!url && !token) return null;
  if (!url || !token) throw new Error('Set both TENCENT_API_URL and KANKAN_PROBE_TOKEN');
  const endpoint = URL.parse(url);
  if (!endpoint || endpoint.protocol !== 'https:' || endpoint.username || endpoint.password) {
    throw new Error('Expected an HTTPS service URL without credentials');
  }

  return async urls => {
    let response;
    try {
      response = await request(endpoint, {
        method: 'POST',
        redirect: 'error',
        signal: AbortSignal.timeout(15000),
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ token, urls }),
      });
    } catch {
      throw new Error('Remote check unavailable');
    }
    if (!response.ok) throw new Error('Remote check HTTP ' + response.status);
    const data = await response.json().catch(() => null);
    const sent = new Set(urls);
    if (!Array.isArray(data?.aliveUrls) || data.aliveUrls.some(url => !sent.has(url))) {
      throw new Error('Unexpected remote check response');
    }
    return data.aliveUrls;
  };
}

if (require.main === module) {
  const check = createCheck();
  if (check) {
    check([]).then(() => console.log('Remote authentication verified with an empty list'))
      .catch(error => {
        console.error(error.message);
        process.exitCode = 1;
      });
  } else {
    console.log('Remote checks disabled');
  }
}
module.exports = { createCheck };
