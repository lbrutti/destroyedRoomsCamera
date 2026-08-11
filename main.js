let video = null;
let capturedImage = null;
let bandWidth = 80;
let overlapPercent = 25;
const maxPreviewWidth = 900;
const maxPreviewSlices = 60;
let canvas;
let renderToken = 0;

function setup() {
  canvas = createCanvas(800, 500);
  canvas.parent('canvas-container');
  background(245);
  noLoop();
  drawPlaceholder();

  const fileInput = document.getElementById('file-input');
  const startCameraButton = document.getElementById('start-camera');
  const captureButton = document.getElementById('capture-photo');
  const clearButton = document.getElementById('clear-photo');
  const widthInput = document.getElementById('band-width');
  const overlapInput = document.getElementById('overlap-percent');
  const widthValue = document.getElementById('band-width-value');
  const overlapValue = document.getElementById('overlap-value');

  widthValue.textContent = `${bandWidth} px`;
  overlapValue.textContent = `${overlapPercent}%`;

  fileInput.addEventListener('change', handleFileUpload);
  startCameraButton.addEventListener('click', startCamera);
  captureButton.addEventListener('click', capturePhoto);
  clearButton.addEventListener('click', resetApp);
  widthInput.addEventListener('input', () => {
    bandWidth = Number(widthInput.value);
    widthValue.textContent = `${bandWidth} px`;
    if (capturedImage) {
      renderSlices();
    }
  });
  overlapInput.addEventListener('input', () => {
    overlapPercent = Number(overlapInput.value);
    overlapValue.textContent = `${overlapPercent}%`;
    if (capturedImage) {
      renderSlices();
    }
  });
}

function draw() {
  background(245);
  if (capturedImage) {
    image(capturedImage, 0, 0, width, height);
  } else if (video) {
    image(video, 0, 0, width, height);
  } else {
    drawPlaceholder();
  }
}

function drawPlaceholder() {
  background(245);
  fill(100);
  noStroke();
  textAlign(CENTER, CENTER);
  textSize(18);
  text('Upload an image or start the camera to slice a photo.', width / 2, height / 2);
}

function startCamera() {
  if (video) {
    return;
  }

  video = createCapture(VIDEO, () => {
    document.getElementById('capture-photo').disabled = false;
  });
  video.size(640, 480);
  video.hide();
  resizeCanvas(800, 500);
  loop();
}

function capturePhoto() {
  if (!video) {
    return;
  }

  capturedImage = video.get();
  updatePreviewSize(capturedImage);
  renderSlices();
}

function handleFileUpload(event) {
  const file = event.target.files[0];
  if (!file) {
    return;
  }

  const container = document.getElementById('slices-container');
  container.innerHTML = '';

  const loadingMessage = document.createElement('div');
  loadingMessage.className = 'text-muted';
  loadingMessage.textContent = 'Loading image...';
  container.appendChild(loadingMessage);

  const objectUrl = URL.createObjectURL(file);
  loadImage(objectUrl, (img) => {
    URL.revokeObjectURL(objectUrl);
    capturedImage = img;
    updatePreviewSize(img);
    renderSlices();
    loop();
  }, () => {
    URL.revokeObjectURL(objectUrl);
    container.innerHTML = '';
    loadingMessage.textContent = 'Could not load the selected image.';
    container.appendChild(loadingMessage);
  });
}

function resetApp() {
  const fileInput = document.getElementById('file-input');
  const captureButton = document.getElementById('capture-photo');
  fileInput.value = '';
  capturedImage = null;
  renderToken += 1;
  if (video) {
    video.remove();
    video = null;
  }
  captureButton.disabled = true;
  resizeCanvas(800, 500);
  clearSlices();
  drawPlaceholder();
}

function updatePreviewSize(img) {
  const scale = min(1, maxPreviewWidth / img.width);
  const widthPx = floor(img.width * scale);
  const heightPx = floor(img.height * scale);
  resizeCanvas(widthPx, heightPx);
  loop();
}

function renderSlices() {
  const container = document.getElementById('slices-container');
  const token = ++renderToken;
  container.innerHTML = '';
  if (!capturedImage) {
    return;
  }

  const actualBandWidth = min(bandWidth, capturedImage.width);
  const overlapPixels = floor((actualBandWidth * overlapPercent) / 100);
  const step = max(1, actualBandWidth - overlapPixels);
  let positions = [];
  let x = 0;

  while (x < capturedImage.width) {
    positions.push(x);
    x += step;
  }

  const lastStart = positions[positions.length - 1];
  if (lastStart + actualBandWidth < capturedImage.width) {
    positions.push(max(0, capturedImage.width - actualBandWidth));
  }

  positions = [...new Set(positions)];
  const previewPositions = positions.slice(0, maxPreviewSlices);

  const loadingMessage = document.createElement('div');
  loadingMessage.className = 'text-muted';
  loadingMessage.id = 'slice-loading';
  loadingMessage.textContent = previewPositions.length < positions.length
    ? `Generating ${previewPositions.length} of ${positions.length} previews...`
    : `Generating ${previewPositions.length} previews...`;
  container.appendChild(loadingMessage);

  let index = 0;

  const processNextBatch = () => {
    if (token !== renderToken) {
      return;
    }

    const batchSize = 4;
    for (let batch = 0; batch < batchSize && index < previewPositions.length; batch += 1) {
      const start = previewPositions[index];
      const sliceCanvas = createGraphics(actualBandWidth, capturedImage.height);
      sliceCanvas.clear();
      sliceCanvas.image(capturedImage, -start, 0);
      const imgData = sliceCanvas.canvas.toDataURL('image/png');

      const sliceCard = document.createElement('div');
      sliceCard.className = 'slice-card';

      const label = document.createElement('div');
      label.className = 'slice-label';
      label.textContent = `Band ${index + 1} @ ${start}px`;

      const imageEl = document.createElement('img');
      imageEl.className = 'slice-preview';
      imageEl.src = imgData;
      imageEl.alt = `Band ${index + 1}`;

      sliceCard.appendChild(label);
      sliceCard.appendChild(imageEl);
      container.appendChild(sliceCard);
      index += 1;
    }

    const loading = document.getElementById('slice-loading');
    if (loading) {
      if (index >= previewPositions.length) {
        loading.remove();
      } else {
        loading.textContent = `Generating ${previewPositions.length - index} more previews...`;
      }
    }

    if (index < previewPositions.length) {
      setTimeout(processNextBatch, 0);
    }
  };

  setTimeout(processNextBatch, 0);
}

function clearSlices() {
  const container = document.getElementById('slices-container');
  container.innerHTML = '';
}
