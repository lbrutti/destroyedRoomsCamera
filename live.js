const settings = {
  bandWidth: 80,
  overlapPercent: 25,
  columnOffset: 0,
  rowOffset: 0
};

let cameraStream = null;
let recording = null;
let recordedChunks = [];
let recordedUrl = null;
let animationFrame = null;
let canvasStream = null;
let recordedBlob = null;

const sourceVideo = document.getElementById('source-video');
const effectCanvas = document.getElementById('effect-canvas');
const effectContext = effectCanvas.getContext('2d');
const controls = {
  startCamera: document.getElementById('start-camera'),
  cameraFacing: document.getElementById('camera-facing'),
  recordVideo: document.getElementById('record-video'),
  stopRecording: document.getElementById('stop-recording'),
  randomize: document.getElementById('randomize-settings'),
  downloadVideo: document.getElementById('download-video'),
  shareVideo: document.getElementById('share-video'),
  recordedVideo: document.getElementById('recorded-video'),
  status: document.getElementById('status'),
  width: document.getElementById('band-width'),
  widthValue: document.getElementById('band-width-value'),
  overlap: document.getElementById('overlap-percent'),
  overlapValue: document.getElementById('overlap-value'),
  columnOffset: document.getElementById('column-offset'),
  columnOffsetValue: document.getElementById('column-offset-value'),
  columnOffsetMax: document.getElementById('column-offset-max'),
  rowOffset: document.getElementById('row-offset'),
  rowOffsetValue: document.getElementById('row-offset-value'),
  rowOffsetMax: document.getElementById('row-offset-max')
};

controls.shareVideo.hidden = !navigator.share;

function setStatus(message) {
  controls.status.textContent = message;
}

function setSettingLabels() {
  controls.widthValue.textContent = `${settings.bandWidth} px`;
  controls.overlapValue.textContent = `${settings.overlapPercent}%`;
  controls.columnOffsetValue.textContent = `${settings.columnOffset} px`;
  controls.rowOffsetValue.textContent = `${settings.rowOffset} px`;
}

function updateOffsetLimits() {
  const width = effectCanvas.width;
  const height = effectCanvas.height;
  const columnMax = Math.max(0, width - 1);
  const rowMax = Math.max(0, height - 1);

  controls.columnOffset.max = columnMax;
  controls.columnOffsetMax.textContent = `${columnMax} px`;
  controls.rowOffset.max = rowMax;
  controls.rowOffsetMax.textContent = `${rowMax} px`;

  settings.columnOffset = Math.min(settings.columnOffset, columnMax);
  settings.rowOffset = Math.min(settings.rowOffset, rowMax);
  controls.columnOffset.value = settings.columnOffset;
  controls.rowOffset.value = settings.rowOffset;
  setSettingLabels();
}

function renderEffect() {
  if (!sourceVideo.videoWidth || !sourceVideo.videoHeight) {
    return;
  }

  if (effectCanvas.width !== sourceVideo.videoWidth || effectCanvas.height !== sourceVideo.videoHeight) {
    effectCanvas.width = sourceVideo.videoWidth;
    effectCanvas.height = sourceVideo.videoHeight;
    updateOffsetLimits();
  }

  const imageWidth = effectCanvas.width;
  const imageHeight = effectCanvas.height;
  const tileSize = Math.min(settings.bandWidth, imageWidth, imageHeight);
  const overlapPixels = Math.floor(tileSize * settings.overlapPercent / 100);
  const step = Math.max(1, tileSize - overlapPixels);
  const columnStart = Math.min(settings.columnOffset, imageWidth - 1);
  const rowStart = Math.min(settings.rowOffset, imageHeight - 1);
  const columnCount = Math.max(1, Math.ceil(imageWidth / step));
  const rowCount = Math.max(1, Math.ceil(imageHeight / step));

  effectContext.clearRect(0, 0, imageWidth, imageHeight);
  effectContext.save();
  effectContext.imageSmoothingEnabled = false;

  for (let rowIndex = 0; rowIndex < rowCount; rowIndex += 1) {
    const targetY = rowIndex * tileSize;
    const tileHeight = Math.min(tileSize, imageHeight - targetY);
    const sourceY = (rowStart + rowIndex * step) % imageHeight;
    if (tileHeight <= 0) {
      continue;
    }

    for (let columnIndex = 0; columnIndex < columnCount; columnIndex += 1) {
      const targetX = columnIndex * tileSize;
      const tileWidth = Math.min(tileSize, imageWidth - targetX);
      const sourceX = (columnStart + columnIndex * step) % imageWidth;
      if (tileWidth <= 0) {
        continue;
      }

      drawWrappedTile(sourceX, sourceY, tileWidth, tileHeight, targetX, targetY, imageWidth, imageHeight);
    }
  }

  effectContext.restore();
}

function drawWrappedTile(sourceX, sourceY, tileWidth, tileHeight, targetX, targetY, imageWidth, imageHeight) {
  let remainingHeight = tileHeight;
  let currentSourceY = sourceY;
  let currentTargetY = targetY;

  while (remainingHeight > 0) {
    const sourceHeight = Math.min(remainingHeight, imageHeight - currentSourceY);
    let remainingWidth = tileWidth;
    let currentSourceX = sourceX;
    let currentTargetX = targetX;

    while (remainingWidth > 0) {
      const sourceWidth = Math.min(remainingWidth, imageWidth - currentSourceX);
      effectContext.drawImage(
        sourceVideo,
        currentSourceX,
        currentSourceY,
        sourceWidth,
        sourceHeight,
        currentTargetX,
        currentTargetY,
        sourceWidth,
        sourceHeight
      );
      remainingWidth -= sourceWidth;
      currentTargetX += sourceWidth;
      currentSourceX = (currentSourceX + sourceWidth) % imageWidth;
    }

    remainingHeight -= sourceHeight;
    currentTargetY += sourceHeight;
    currentSourceY = (currentSourceY + sourceHeight) % imageHeight;
  }
}

function renderLoop() {
  renderEffect();
  animationFrame = requestAnimationFrame(renderLoop);
}

function stopCamera() {
  if (animationFrame) {
    cancelAnimationFrame(animationFrame);
    animationFrame = null;
  }
  if (recording && recording.state !== 'inactive') {
    recording.stop();
  }
  if (canvasStream) {
    canvasStream.getTracks().forEach((track) => track.stop());
    canvasStream = null;
  }
  if (cameraStream) {
    cameraStream.getTracks().forEach((track) => track.stop());
    cameraStream = null;
  }
  sourceVideo.pause();
  sourceVideo.srcObject = null;
}

async function startCamera() {
  try {
    if (cameraStream) {
      cameraStream.getTracks().forEach((track) => track.stop());
      cameraStream = null;
    }
    cameraStream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: controls.cameraFacing.value },
      audio: true
    });
    sourceVideo.srcObject = cameraStream;
    await sourceVideo.play();
    controls.startCamera.disabled = true;
    controls.recordVideo.disabled = false;
    setStatus('Live preview is ready.');
    renderLoop();
  } catch (error) {
    cameraStream = null;
    controls.startCamera.disabled = false;
    controls.recordVideo.disabled = true;
    setStatus('Camera access was not available. Check browser permissions.');
    console.error('Could not start the camera.', error);
  }
}

function startRecording() {
  if (!cameraStream || recording) {
    return;
  }

  canvasStream = effectCanvas.captureStream(30);
  const recordingStream = new MediaStream([
    ...canvasStream.getVideoTracks(),
    ...cameraStream.getAudioTracks()
  ]);
  const mimeType = getSupportedMimeType();
  recording = mimeType ? new MediaRecorder(recordingStream, { mimeType }) : new MediaRecorder(recordingStream);
  recordedChunks = [];
  recording.addEventListener('dataavailable', (event) => {
    if (event.data.size > 0) {
      recordedChunks.push(event.data);
    }
  });
  recording.addEventListener('stop', finishRecording, { once: true });
  recording.start();
  controls.cameraFacing.disabled = true;
  controls.recordVideo.disabled = true;
  controls.stopRecording.disabled = false;
  setStatus('Recording processed video...');
}

function stopRecording() {
  if (!recording) {
    return;
  }

  recording.stop();
  controls.stopRecording.disabled = true;
  controls.recordVideo.disabled = false;
}

function finishRecording() {
  const type = recording.mimeType || 'video/webm';
  recordedBlob = new Blob(recordedChunks, { type });
  recordedUrl = URL.createObjectURL(recordedBlob);
  controls.recordedVideo.src = recordedUrl;
  controls.downloadVideo.href = recordedUrl;
  controls.downloadVideo.download = `destroyed-rooms-live.${type.includes('mp4') ? 'mp4' : 'webm'}`;
  controls.downloadVideo.classList.remove('disabled');
  controls.downloadVideo.removeAttribute('aria-disabled');
  controls.shareVideo.disabled = false;
  recording = null;
  controls.cameraFacing.disabled = false;
  setStatus('Recording ready to preview or download.');
}

async function shareVideo() {
  if (!recordedBlob || !navigator.share) {
    return;
  }

  const extension = recordedBlob.type.includes('mp4') ? 'mp4' : 'webm';
  const file = new File([recordedBlob], `destroyed-rooms-live.${extension}`, { type: recordedBlob.type });
  if (navigator.canShare && !navigator.canShare({ files: [file] })) {
    return;
  }

  try {
    await navigator.share({ files: [file], title: 'Destroyed Rooms live recording' });
  } catch (error) {
    if (error.name !== 'AbortError') {
      console.error('Could not share the video.', error);
    }
  }
}

function getSupportedMimeType() {
  const candidates = ['video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm'];
  return candidates.find((type) => MediaRecorder.isTypeSupported(type)) || '';
}

function randomizeSettings() {
  settings.bandWidth = randomInteger(20, 400);
  settings.overlapPercent = randomInteger(0, 80);
  settings.columnOffset = randomInteger(0, Number(controls.columnOffset.max));
  settings.rowOffset = randomInteger(0, Number(controls.rowOffset.max));
  controls.width.value = settings.bandWidth;
  controls.overlap.value = settings.overlapPercent;
  controls.columnOffset.value = settings.columnOffset;
  controls.rowOffset.value = settings.rowOffset;
  setSettingLabels();
}

function randomInteger(minimum, maximum) {
  return Math.floor(Math.random() * (maximum - minimum + 1)) + minimum;
}

function setupTheme() {
  const themeToggle = document.getElementById('theme-toggle');
  const applyTheme = (theme) => {
    document.documentElement.classList.toggle('dark-theme', theme === 'dark');
    themeToggle.textContent = theme === 'dark' ? 'Light Theme' : 'Dark Theme';
    localStorage.setItem('theme', theme);
  };
  applyTheme(localStorage.getItem('theme') || 'light');
  themeToggle.addEventListener('click', () => {
    const currentTheme = document.documentElement.classList.contains('dark-theme') ? 'dark' : 'light';
    applyTheme(currentTheme === 'dark' ? 'light' : 'dark');
  });
}

controls.startCamera.addEventListener('click', startCamera);
controls.cameraFacing.addEventListener('change', () => {
  if (cameraStream && !recording) {
    startCamera();
  }
});
controls.recordVideo.addEventListener('click', startRecording);
controls.shareVideo.addEventListener('click', shareVideo);
controls.stopRecording.addEventListener('click', stopRecording);
controls.randomize.addEventListener('click', randomizeSettings);
controls.width.addEventListener('input', () => {
  settings.bandWidth = Number(controls.width.value);
  setSettingLabels();
});
controls.overlap.addEventListener('input', () => {
  settings.overlapPercent = Number(controls.overlap.value);
  setSettingLabels();
});
controls.columnOffset.addEventListener('input', () => {
  settings.columnOffset = Number(controls.columnOffset.value);
  setSettingLabels();
});
controls.rowOffset.addEventListener('input', () => {
  settings.rowOffset = Number(controls.rowOffset.value);
  setSettingLabels();
});

window.addEventListener('pagehide', stopCamera);

setSettingLabels();
updateOffsetLimits();
setupTheme();
