let video = null;
let capturedImage = null;
let sliceOutput = null;
let bandWidth = 80;
let overlapPercent = 25;
let columnOffset = 0;
let rowOffset = 0;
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
  const cameraFacingSelect = document.getElementById('camera-facing');
  const captureButton = document.getElementById('capture-photo');
  const shareButton = document.getElementById('share-image');
  const clearButton = document.getElementById('clear-photo');
  const downloadButton = document.getElementById('download-image');
  const randomizeButton = document.getElementById('randomize-settings');
  const widthInput = document.getElementById('band-width');
  const overlapInput = document.getElementById('overlap-percent');
  const columnOffsetInput = document.getElementById('column-offset');
  const rowOffsetInput = document.getElementById('row-offset');
  const widthValue = document.getElementById('band-width-value');
  const overlapValue = document.getElementById('overlap-value');
  const columnOffsetValue = document.getElementById('column-offset-value');
  const rowOffsetValue = document.getElementById('row-offset-value');

  shareButton.hidden = !navigator.share;

  widthValue.textContent = `${bandWidth} px`;
  overlapValue.textContent = `${overlapPercent}%`;
  columnOffsetValue.textContent = `${columnOffset} px`;
  rowOffsetValue.textContent = `${rowOffset} px`;
  updateOffsetMax(columnOffsetInput, columnOffsetValue, document.getElementById('column-offset-max'), 'width');
  updateOffsetMax(rowOffsetInput, rowOffsetValue, document.getElementById('row-offset-max'), 'height');

  fileInput.addEventListener('change', handleFileUpload);
  startCameraButton.addEventListener('click', startCamera);
  cameraFacingSelect.addEventListener('change', () => {
    if (video) {
      video.remove();
      video = null;
      captureButton.disabled = true;
      startCamera();
    }
  });
  captureButton.addEventListener('click', capturePhoto);
  shareButton.addEventListener('click', shareImage);
  clearButton.addEventListener('click', resetApp);
  downloadButton.addEventListener('click', downloadImage);
  randomizeButton.addEventListener('click', randomizeSettings);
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
  columnOffsetInput.addEventListener('input', () => {
    columnOffset = Number(columnOffsetInput.value);
    columnOffsetValue.textContent = `${columnOffset} px`;
    if (capturedImage) {
      renderSlices();
    }
  });
  rowOffsetInput.addEventListener('input', () => {
    rowOffset = Number(rowOffsetInput.value);
    rowOffsetValue.textContent = `${rowOffset} px`;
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

  const cameraFacing = document.getElementById('camera-facing').value;
  video = createCapture({ video: { facingMode: cameraFacing }, audio: false }, () => {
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
  document.getElementById('download-image').disabled = true;
  renderToken += 1;
  stopCamera();
  captureButton.disabled = true;
  resizeCanvas(800, 500);
  drawPlaceholder();
}

function stopCamera() {
  if (!video) {
    return;
  }

  const stream = video.elt.srcObject;
  if (stream) {
    stream.getTracks().forEach((track) => track.stop());
  }
  video.remove();
  video = null;
}

window.addEventListener('pagehide', stopCamera);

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

  updateOffsetMax(
    document.getElementById('column-offset'),
    document.getElementById('column-offset-value'),
    document.getElementById('column-offset-max'),
    'width'
  );
  updateOffsetMax(
    document.getElementById('row-offset'),
    document.getElementById('row-offset-value'),
    document.getElementById('row-offset-max'),
    'height'
  );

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
  const columnStart = constrain(columnOffset, 0, capturedImage.width - 1);
  const rowStart = constrain(rowOffset, 0, capturedImage.height - 1);

  // compute number of slices required to cover the image once
  const imageWidth = capturedImage.width;
  const imageHeight = capturedImage.height;
  const nSlices = max(1, ceil(imageWidth / step));
  const nRows = max(1, ceil(imageHeight / step));
  const columnPositions = new Array(nSlices).fill(0).map((_, i) => (columnStart + i * step) % imageWidth);
  const rowPositions = new Array(nRows).fill(0).map((_, i) => (rowStart + i * step) % imageHeight);
  console.debug('renderSlices:', { columnOffset, rowOffset, actualBandWidth, overlapPixels, step, nSlices, nRows });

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
  document.getElementById('download-image').disabled = false;
  document.getElementById('share-image').disabled = false;
  resizeCanvas(outputWidth, outputHeight);
  redraw();
}

function downloadImage() {
  if (!sliceOutput) {
    return;
  }

  saveCanvas(sliceOutput.canvas, 'destroyed-rooms-result', 'png');
}

async function shareImage() {
  if (!sliceOutput || !navigator.share) {
    return;
  }

  sliceOutput.canvas.toBlob(async (blob) => {
    if (!blob) {
      return;
    }
    const file = new File([blob], 'destroyed-rooms-result.png', { type: 'image/png' });
    if (!navigator.canShare || !navigator.canShare({ files: [file] })) {
      return;
    }

    try {
      await navigator.share({ files: [file], title: 'Destroyed Rooms result' });
    } catch (error) {
      if (error.name !== 'AbortError') {
        console.error('Could not share the image.', error);
      }
    }
  }, 'image/png');
}

function updateOffsetMax(offsetInput, offsetValue, offsetMaxLabel, axis) {
  const imageSize = capturedImage ? capturedImage[axis] : 0;
  const maxOffset = max(0, imageSize - 1);

  offsetInput.max = maxOffset;
  offsetMaxLabel.textContent = `${maxOffset}px`;
  const offset = axis === 'width' ? columnOffset : rowOffset;
  if (offset > maxOffset) {
    if (axis === 'width') {
      columnOffset = maxOffset;
    } else {
      rowOffset = maxOffset;
    }
    offsetInput.value = maxOffset;
    offsetValue.textContent = `${maxOffset} px`;
  }
}

function randomizeSettings() {
  bandWidth = floor(random(20, 401));
  overlapPercent = floor(random(0, 81));
  const columnMax = capturedImage ? capturedImage.width - 1 : 0;
  const rowMax = capturedImage ? capturedImage.height - 1 : 0;
  columnOffset = floor(random(0, columnMax + 1));
  rowOffset = floor(random(0, rowMax + 1));

  document.getElementById('band-width').value = bandWidth;
  document.getElementById('overlap-percent').value = overlapPercent;
  document.getElementById('column-offset').value = columnOffset;
  document.getElementById('row-offset').value = rowOffset;
  document.getElementById('band-width-value').textContent = `${bandWidth} px`;
  document.getElementById('overlap-value').textContent = `${overlapPercent}%`;
  document.getElementById('column-offset-value').textContent = `${columnOffset} px`;
  document.getElementById('row-offset-value').textContent = `${rowOffset} px`;

  if (capturedImage) {
    renderSlices();
  }
}

function clearSlices() {
  sliceOutput = null;
}
