let video = null;
let capturedImage = null;
let sliceOutput = null;
let bandWidth = 80;
let overlapPercent = 25;
let startOffset = 0;
const maxPreviewWidth = 900;
let canvas;
let renderToken = 0;

function setup() {
  canvas = createCanvas(800, 500);
  canvas.parent('canvas-container');
  background(245);
  noLoop();
  drawPlaceholder();

  // theme toggle
  const themeToggle = document.getElementById('theme-toggle');
  function applyTheme(theme) {
    if (theme === 'dark') {
      document.documentElement.classList.add('dark-theme');
      themeToggle.textContent = 'Light Theme';
      localStorage.setItem('theme', 'dark');
    } else {
      document.documentElement.classList.remove('dark-theme');
      themeToggle.textContent = 'Dark Theme';
      localStorage.setItem('theme', 'light');
    }
  }
  const savedTheme = localStorage.getItem('theme') || 'light';
  applyTheme(savedTheme);
  themeToggle.addEventListener('click', () => {
    const current = document.documentElement.classList.contains('dark-theme') ? 'dark' : 'light';
    applyTheme(current === 'dark' ? 'light' : 'dark');
  });

  const fileInput = document.getElementById('file-input');
  const startCameraButton = document.getElementById('start-camera');
  const captureButton = document.getElementById('capture-photo');
  const clearButton = document.getElementById('clear-photo');
  const widthInput = document.getElementById('band-width');
  const overlapInput = document.getElementById('overlap-percent');
  const offsetInput = document.getElementById('start-offset');
  const offsetMaxLabel = document.getElementById('start-offset-max');
  const widthValue = document.getElementById('band-width-value');
  const overlapValue = document.getElementById('overlap-value');
  const offsetValue = document.getElementById('start-offset-value');

  widthValue.textContent = `${bandWidth} px`;
  overlapValue.textContent = `${overlapPercent}%`;
  offsetValue.textContent = `${startOffset}px`;
  offsetMaxLabel.textContent = `0 px`;
  updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel);

  fileInput.addEventListener('change', handleFileUpload);
  startCameraButton.addEventListener('click', startCamera);
  captureButton.addEventListener('click', capturePhoto);
  clearButton.addEventListener('click', resetApp);
  widthInput.addEventListener('input', () => {
    bandWidth = Number(widthInput.value);
    widthValue.textContent = `${bandWidth} px`;
    updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel);
    if (capturedImage) {
      renderSlices();
    }
  });
  overlapInput.addEventListener('input', () => {
    overlapPercent = Number(overlapInput.value);
    overlapValue.textContent = `${overlapPercent}%`;
    updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel);
    if (capturedImage) {
      renderSlices();
    }
  });
  offsetInput.addEventListener('input', () => {
    startOffset = Number(offsetInput.value);
    offsetValue.textContent = `${startOffset}px`;
    if (capturedImage) {
      renderSlices();
    }
  });
}

function draw() {
  background(245);
  if (sliceOutput) {
    image(sliceOutput, 0, 0, width, height);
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
}

function capturePhoto() {
  if (!video) {
    return;
  }

  const fullImage = video.get();
  preparePreviewImage(fullImage);
}

function handleFileUpload(event) {
  const file = event.target.files[0];
  if (!file) {
    return;
  }

  const objectUrl = URL.createObjectURL(file);
  loadImage(objectUrl, (img) => {
    URL.revokeObjectURL(objectUrl);
    preparePreviewImage(img);
  }, () => {
    URL.revokeObjectURL(objectUrl);
    console.error('Could not load the selected image.');
  });
}

function resetApp() {
  const fileInput = document.getElementById('file-input');
  const captureButton = document.getElementById('capture-photo');
  fileInput.value = '';
  capturedImage = null;
  sliceOutput = null;
  renderToken += 1;
  if (video) {
    video.remove();
    video = null;
  }
  captureButton.disabled = true;
  resizeCanvas(800, 500);
  drawPlaceholder();
}

function preparePreviewImage(img) {
  const scale = min(1, maxPreviewWidth / img.width);
  const widthPx = floor(img.width * scale);
  const heightPx = floor(img.height * scale);

  const preview = createGraphics(widthPx, heightPx);
  preview.clear();
  preview.image(img, 0, 0, widthPx, heightPx);

  capturedImage = preview;
  sliceOutput = null;
  updatePreviewSize(preview);

  const offsetInput = document.getElementById('start-offset');
  const offsetValue = document.getElementById('start-offset-value');
  const offsetMaxLabel = document.getElementById('start-offset-max');
  updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel);

  renderSlices();
}

function updatePreviewSize(img) {
  resizeCanvas(img.width, img.height);
  redraw();
}

function renderSlices() {
  const token = ++renderToken;
  if (!capturedImage) {
    sliceOutput = null;
    redraw();
    return;
  }

  const actualBandWidth = min(bandWidth, capturedImage.width);
  const overlapPixels = floor((actualBandWidth * overlapPercent) / 100);
  const step = max(1, actualBandWidth - overlapPixels);
  const maxOffset = max(0, capturedImage.width - 1);
  const start = constrain(startOffset, 0, maxOffset);

  // compute number of slices required to cover the image once
  const imageWidth = capturedImage.width;
  const imageHeight = capturedImage.height;
  const nSlices = max(1, ceil(imageWidth / step));
  const nRows = max(1, ceil(imageHeight / step));
  const columnPositions = new Array(nSlices).fill(0).map((_, i) => (start + i * step) % imageWidth);
  const rowPositions = new Array(nRows).fill(0).map((_, i) => (start + i * step) % imageHeight);
  console.debug('renderSlices:', { startOffset, actualBandWidth, overlapPixels, step, nSlices, nRows });

  // Crop the sliced output to the original image width
  const outputWidth = capturedImage.width;
  const outputHeight = capturedImage.height;
  const combined = createGraphics(outputWidth, outputHeight);
  combined.clear();

  rowPositions.forEach((srcStartY, rowIndex) => {
    const targetY = rowIndex * actualBandWidth;
    const rowHeight = min(actualBandWidth, outputHeight - targetY);
    if (rowHeight <= 0) {
      return;
    }

    columnPositions.forEach((srcStartX, columnIndex) => {
      if (token !== renderToken) {
        return;
      }
      const targetX = columnIndex * actualBandWidth;
      const columnWidth = min(actualBandWidth, outputWidth - targetX);
      if (columnWidth <= 0) {
        return;
      }

      let remainingHeight = rowHeight;
      let srcY = srcStartY;
      let dstY = targetY;
      while (remainingHeight > 0) {
        const sourceHeight = min(remainingHeight, imageHeight - srcY);
        let remainingWidth = columnWidth;
        let srcX = srcStartX;
        let dstX = targetX;
        while (remainingWidth > 0) {
          const sourceWidth = min(remainingWidth, imageWidth - srcX);
          combined.copy(
            capturedImage,
            srcX,
            srcY,
            sourceWidth,
            sourceHeight,
            dstX,
            dstY,
            sourceWidth,
            sourceHeight
          );
          remainingWidth -= sourceWidth;
          dstX += sourceWidth;
          srcX = (srcX + sourceWidth) % imageWidth;
        }
        remainingHeight -= sourceHeight;
        dstY += sourceHeight;
        srcY = (srcY + sourceHeight) % imageHeight;
      }
    });
  });

  sliceOutput = combined;
  resizeCanvas(outputWidth, outputHeight);
  redraw();
}

function updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel) {
  const imageSize = capturedImage ? max(capturedImage.width, capturedImage.height) : 0;
  const maxOffset = max(0, imageSize - 1);

  offsetInput.max = maxOffset;
  offsetMaxLabel.textContent = `${maxOffset}px`;
  if (startOffset > maxOffset) {
    startOffset = maxOffset;
    offsetInput.value = startOffset;
    offsetValue.textContent = `${startOffset}px`;
  }
}

function clearSlices() {
  sliceOutput = null;
}
