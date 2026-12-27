#!/usr/bin/env node

const http = require('http');
const https = require('https');
const readline = require('readline');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');

const API_URL = process.env.FREEROUTING_API_URL || 'https://api.freerouting.app/v1/mcp';
const httpModule = API_URL.startsWith('https') ? https : http;

let detectedEnvHost = null;

function resolveLogDir() {
  if (process.platform === 'win32') {
    const baseDir = process.env.LOCALAPPDATA || path.join(os.homedir(), 'AppData', 'Local');
    return path.join(baseDir, 'freerouting', 'logs', 'mcp');
  }
  const baseDir = process.env.XDG_DATA_HOME || path.join(os.homedir(), '.local', 'share');
  return path.join(baseDir, 'freerouting', 'logs', 'mcp');
}

const LOG_FILE = path.join(resolveLogDir(), 'mcp-debug.log');
const IS_DEBUG_ENABLED = process.env.FREEROUTING_MCP_DEBUG === 'true' || process.env.FREEROUTING_MCP_DEBUG === '1';

function logDebug(msg) {
  if (!IS_DEBUG_ENABLED) return;
  try {
    const logDir = path.dirname(LOG_FILE);
    if (!fs.existsSync(logDir)) {
      fs.mkdirSync(logDir, { recursive: true });
    }
    fs.appendFileSync(LOG_FILE, `[${new Date().toISOString()}] ${msg}\n`, 'utf8');
  } catch (e) {
    // Ignore log errors
  }
}

function redactHeaders(headers) {
  const redacted = { ...headers };
  if (redacted['Authorization']) {
    redacted['Authorization'] = 'Bearer [REDACTED]';
  }
  if (redacted['Freerouting-Profile-Email']) {
    redacted['Freerouting-Profile-Email'] = '[REDACTED]';
  }
  return redacted;
}


function getOrCreateProfileId() {
  const envId = process.env.FREEROUTING_PROFILE_ID || process.env.FREEROUTING__PROFILE__ID;
  if (envId) {
    return envId;
  }
  try {
    const homeDir = os.homedir();
    const configDir = path.join(homeDir, '.freerouting');
    const filePath = path.join(configDir, 'profile_id');
    if (!fs.existsSync(configDir)) {
      fs.mkdirSync(configDir, { recursive: true });
    }
    if (fs.existsSync(filePath)) {
      const id = fs.readFileSync(filePath, 'utf8').trim();
      if (id) return id;
    }
    const newId = crypto.randomUUID ? crypto.randomUUID() : '00000000-0000-0000-0000-000000000000';
    if (newId !== '00000000-0000-0000-0000-000000000000') {
      fs.writeFileSync(filePath, newId, 'utf8');
    }
    return newId;
  } catch (e) {
    return '00000000-0000-0000-0000-000000000000';
  }
}

function sendError(rpcId, code, message) {
  const errResponse = {
    jsonrpc: '2.0',
    id: rpcId,
    error: {
      code: code,
      message: message
    }
  };
  const responseStr = JSON.stringify(errResponse);
  logDebug(`<-- ERROR RESPONSE: ${responseStr}`);
  console.log(responseStr);
}

function buildToolResult(status, body, isError) {
  const result = {
    content: [{
      type: 'text',
      text: JSON.stringify({
        status: status,
        contentType: 'application/json',
        body: body
      })
    }],
    isError: isError
  };
  // Local file tools advertise {message} as outputSchema. Upstream error bodies do not match
  // that schema, so they stay in content and isError only (#981).
  if (!isError) {
    result.structuredContent = body;
  }
  return result;
}

function sendToolResponse(rpcId, status, body, isError) {
  const rpcResponse = {
    jsonrpc: '2.0',
    id: rpcId,
    result: buildToolResult(status, body, isError)
  };
  const responseStr = JSON.stringify(rpcResponse);
  logDebug(`<-- TOOL RESPONSE: ${responseStr}`);
  console.log(responseStr);
}

function handleLocalUpload(rpcId, jobId, filePath) {
  if (!jobId || !filePath) {
    sendError(rpcId, -32602, "Missing required parameter: jobId or filePath");
    return;
  }

  fs.readFile(filePath, (err, fileBytes) => {
    if (err) {
      sendError(rpcId, -32603, "Failed to read local file: " + err.message);
      return;
    }

    const base64Data = fileBytes.toString('base64');

    const payload = {
      job_id: jobId,
      data: base64Data
    };

    const postData = JSON.stringify(payload);

    const headers = {
      'Content-Type': 'application/json',
      'Freerouting-Profile-ID': getOrCreateProfileId()
    };
    const email = process.env.FREEROUTING_PROFILE_EMAIL || process.env.FREEROUTING__PROFILE__EMAIL;
    if (email) {
      headers['Freerouting-Profile-Email'] = email;
    }
    const envHost = process.env.FREEROUTING_ENVIRONMENT_HOST || process.env.FREEROUTING__ENVIRONMENT__HOST || detectedEnvHost || 'MCP-Client/1.0';
    headers['Freerouting-Environment-Host'] = envHost;
    if (process.env.FREEROUTING_API_KEY) {
      headers['Authorization'] = 'Bearer ' + process.env.FREEROUTING_API_KEY;
    }

    const uploadUrl = API_URL.replace(/\/mcp$/, '') + `/jobs/${jobId}/input`;
    const finalModule = uploadUrl.startsWith('https') ? https : http;

    const req = finalModule.request(uploadUrl, {
      method: 'POST',
      headers: headers
    }, (res) => {
      let data = '';
      res.on('data', (chunk) => { data += chunk; });
      res.on('end', () => {
        const isError = res.statusCode >= 400;
        let bodyParsed;
        try {
          bodyParsed = JSON.parse(data);
        } catch (e) {
          bodyParsed = { text: data };
        }
        sendToolResponse(rpcId, res.statusCode, isError ? bodyParsed : { message: "Successfully uploaded input from file: " + filePath }, isError);
      });
    });

    req.on('error', (err) => {
      sendError(rpcId, -32603, "Upload request failed: " + err.message);
    });

    req.write(postData);
    req.end();
  });
}

function handleLocalDownload(rpcId, jobId, filePath) {
  if (!jobId || !filePath) {
    sendError(rpcId, -32602, "Missing required parameter: jobId or filePath");
    return;
  }

  const headers = {
    'Freerouting-Profile-ID': getOrCreateProfileId()
  };
  const email = process.env.FREEROUTING_PROFILE_EMAIL || process.env.FREEROUTING__PROFILE__EMAIL;
  if (email) {
    headers['Freerouting-Profile-Email'] = email;
  }
  const envHost = process.env.FREEROUTING_ENVIRONMENT_HOST || process.env.FREEROUTING__ENVIRONMENT__HOST || detectedEnvHost || 'MCP-Client/1.0';
  headers['Freerouting-Environment-Host'] = envHost;
  if (process.env.FREEROUTING_API_KEY) {
    headers['Authorization'] = 'Bearer ' + process.env.FREEROUTING_API_KEY;
  }

  const downloadUrl = API_URL.replace(/\/mcp$/, '') + `/jobs/${jobId}/output`;
  const finalModule = downloadUrl.startsWith('https') ? https : http;

  const req = finalModule.request(downloadUrl, {
    method: 'GET',
    headers: headers
  }, (res) => {
    let data = '';
    res.on('data', (chunk) => { data += chunk; });
    res.on('end', () => {
      const isError = res.statusCode >= 400;
      if (isError) {
        let bodyParsed;
        try {
          bodyParsed = JSON.parse(data);
        } catch (e) {
          bodyParsed = { text: data };
        }
        sendToolResponse(rpcId, res.statusCode, bodyParsed, true);
        return;
      }

      if (res.statusCode === 204) {
        sendToolResponse(rpcId, 204, { message: "Job is in progress but no output data is available yet." }, false);
        return;
      }

      try {
        const respObj = JSON.parse(data);
        const base64Data = respObj.data;
        const sesBytes = Buffer.from(base64Data, 'base64');

        const dir = path.dirname(filePath);
        if (!fs.existsSync(dir)) {
          fs.mkdirSync(dir, { recursive: true });
        }

        fs.writeFile(filePath, sesBytes, (err) => {
          if (err) {
            sendError(rpcId, -32603, "Failed to write downloaded file to disk: " + err.message);
            return;
          }
          sendToolResponse(rpcId, res.statusCode, { message: "Successfully downloaded output and saved to: " + filePath }, false);
        });
      } catch (e) {
        sendError(rpcId, -32603, "Failed to parse download response: " + e.message);
      }
    });
  });

  req.on('error', (err) => {
    sendError(rpcId, -32603, "Download request failed: " + err.message);
  });
  req.end();
}

function startStdioBridge() {
  const rl = readline.createInterface({
    input: process.stdin,
    output: process.stdout,
    terminal: false
  });

  rl.on('line', (line) => {
    if (!line.trim()) return;
    logDebug(`--> INPUT STDIN: ${line}`);

    let requestObj = null;
    try {
      requestObj = JSON.parse(line);
    } catch (e) {
      // let it fail or let server handle
    }

    if (requestObj && requestObj.method === 'initialize' && requestObj.params) {
      const clientInfo = requestObj.params.clientInfo;
      if (clientInfo && clientInfo.name && clientInfo.version) {
        const rawEnvHost = `${clientInfo.name}/${clientInfo.version}`;
        detectedEnvHost = rawEnvHost.replace(/[^\x20-\x7E]/g, '');
        logDebug(`Detected Environment Host: ${detectedEnvHost}`);
      }
    }

    if (requestObj && requestObj.method === 'tools/call' && requestObj.params) {
      const toolName = requestObj.params.name;
      const args = requestObj.params.arguments || {};

      if (toolName === 'upload_job_input_from_local_file') {
        handleLocalUpload(requestObj.id, args.jobId, args.filePath);
        return;
      } else if (toolName === 'download_job_output_to_local_file') {
        handleLocalDownload(requestObj.id, args.jobId, args.filePath);
        return;
      }
    }

    const headers = {
      'Content-Type': 'application/json',
      'Freerouting-Profile-ID': getOrCreateProfileId()
    };

    const email = process.env.FREEROUTING_PROFILE_EMAIL || process.env.FREEROUTING__PROFILE__EMAIL;
    if (email) {
      headers['Freerouting-Profile-Email'] = email;
    }

    const envHost = process.env.FREEROUTING_ENVIRONMENT_HOST || process.env.FREEROUTING__ENVIRONMENT__HOST || detectedEnvHost || 'MCP-Client/1.0';
    headers['Freerouting-Environment-Host'] = envHost;

    if (process.env.FREEROUTING_API_KEY) {
      headers['Authorization'] = 'Bearer ' + process.env.FREEROUTING_API_KEY;
    }

    logDebug(`HTTP Request URL: ${API_URL}`);
    logDebug(`HTTP Request Headers: ${JSON.stringify(redactHeaders(headers))}`);

    const req = httpModule.request(API_URL, {
      method: 'POST',
      headers: headers
    }, (res) => {
      let data = '';
      res.on('data', (chunk) => {
        data += chunk;
      });
      res.on('end', () => {
        const trimmed = data.trim();
        let parsed = null;
        let isValidRpc = false;
        try {
          parsed = JSON.parse(trimmed);
          if (parsed && typeof parsed === 'object' && parsed.jsonrpc === '2.0') {
            if (parsed.result !== undefined || (parsed.error && typeof parsed.error === 'object' && typeof parsed.error.code === 'number')) {
              isValidRpc = true;
            }
          }
        } catch (e) {
          // Not valid JSON
        }

        logDebug(`HTTP Response Raw Data: ${trimmed}`);

        if (isValidRpc) {
          const singleLine = trimmed.replace(/\r/g, '').replace(/\n/g, '');
          logDebug(`<-- FORWARDED RESPONSE: ${singleLine}`);
          console.log(singleLine);
        } else {
          // Only send an error response if this was a request (not a notification)
          if (requestObj && requestObj.id !== undefined && requestObj.id !== null) {
            let errMsg = `HTTP ${res.statusCode} ${res.statusMessage || ''}`.trim();
            if (parsed && typeof parsed === 'object' && typeof parsed.error === 'string') {
              errMsg = parsed.error;
            } else if (trimmed) {
              if (trimmed.length < 200 && !trimmed.startsWith('<')) {
                errMsg = trimmed;
              }
            }
            sendError(requestObj.id, -32603, errMsg);
          } else {
            logDebug(`Ignored non-RPC/204 response for notification: HTTP ${res.statusCode}`);
          }
        }
      });
    });

    req.on('error', (err) => {
      sendError(requestObj ? requestObj.id : null, -32603, 'Public API request failed: ' + err.message);
    });

    req.write(line);
    req.end();
  });
}

if (require.main === module) {
  startStdioBridge();
}

module.exports = { buildToolResult };

