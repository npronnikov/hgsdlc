'use strict';

const DEFAULT_DISTRIBUTION_BASE_URL = 'http://127.0.0.1:8081';
const APP_ARTIFACT_ID = 'human-guided-sdlc';
const GROUP_PATH = 'ru/hgd';

function distributionBaseUrl(embeddedBaseUrl) {
  if (!embeddedBaseUrl || embeddedBaseUrl.startsWith('__')) {
    return DEFAULT_DISTRIBUTION_BASE_URL;
  }
  return embeddedBaseUrl.replace(/\/+$/, '');
}

function nexusUrl(embeddedBaseUrl) {
  return `${distributionBaseUrl(embeddedBaseUrl)}/cli/repository/hgsdlc`;
}

function artifactBaseUrl(embeddedBaseUrl) {
  return `${nexusUrl(embeddedBaseUrl)}/${GROUP_PATH}/${APP_ARTIFACT_ID}`;
}

module.exports = {
  APP_ARTIFACT_ID,
  DEFAULT_DISTRIBUTION_BASE_URL,
  GROUP_PATH,
  artifactBaseUrl,
  distributionBaseUrl,
  nexusUrl,
};
