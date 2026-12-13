import { auth } from './firebase';
import cloudinaryConfig from '../../cloudinary-config.json';

export interface UploadResult {
  url: string;
  bytes: number;
}

/**
 * Uploads a file from the browser. Uses Cloudflare R2 once it is configured on the
 * server; until then it falls back to Cloudinary (unsigned preset in cloudinary-config.json).
 *
 * R2 path:
 * The server (/api/media/upload-url) checks the signed-in user and hands back a
 * 15-minute presigned PUT URL; the file goes directly to R2 (never through Vercel)
 * and the public R2 URL is stored on the content item.
 *
 * (Name kept from the Cloudinary days so every caller keeps working.)
 */
export async function uploadToCloudinary(file: File, onProgress: (percent: number) => void): Promise<UploadResult> {
  const token = await auth.currentUser?.getIdToken();
  if (!token) throw new Error('Sign in again to upload.');
  const contentType = file.type || 'application/octet-stream';
  const r = await fetch('/api/media/upload-url', {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${token}` },
    body: JSON.stringify({ fileName: file.name, contentType, size: file.size }),
  });
  const j = await r.json().catch(() => ({}));
  if (r.status === 503 || r.status === 404) return uploadToCloudinaryUnsigned(file, onProgress); // R2 not set up yet
  if (!r.ok || !j.uploadUrl || !j.url) throw new Error(j.error || 'Could not start the upload.');

  await new Promise<void>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('PUT', j.uploadUrl);
    xhr.setRequestHeader('Content-Type', contentType);
    xhr.upload.onprogress = e => { if (e.lengthComputable) onProgress(Math.round((e.loaded / e.total) * 100)); };
    xhr.onload = () => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error(`Upload failed (${xhr.status}). Check the R2 bucket's CORS settings.`)));
    xhr.onerror = () => reject(new Error('Network error during upload (or the R2 bucket CORS rule is missing).'));
    xhr.send(file);
  });
  onProgress(100);
  return { url: j.url as string, bytes: file.size };
}

/** Cloudinary fallback: unsigned upload preset, no secret in the browser. */
function uploadToCloudinaryUnsigned(file: File, onProgress: (percent: number) => void): Promise<UploadResult> {
  return new Promise((resolve, reject) => {
    const { cloudName, uploadPreset } = cloudinaryConfig as { cloudName: string; uploadPreset: string };
    if (!cloudName || !uploadPreset) { reject(new Error('No file storage is configured.')); return; }
    const form = new FormData();
    form.append('file', file);
    form.append('upload_preset', uploadPreset);
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `https://api.cloudinary.com/v1_1/${cloudName}/auto/upload`);
    xhr.upload.onprogress = e => { if (e.lengthComputable) onProgress(Math.round((e.loaded / e.total) * 100)); };
    xhr.onload = () => {
      try {
        const res = JSON.parse(xhr.responseText);
        if (xhr.status >= 200 && xhr.status < 300 && res.secure_url) resolve({ url: res.secure_url, bytes: res.bytes || file.size });
        else reject(new Error(res.error?.message || 'Upload failed. Check the Cloudinary upload preset is Unsigned.'));
      } catch { reject(new Error('Unexpected response from Cloudinary.')); }
    };
    xhr.onerror = () => reject(new Error('Network error during upload.'));
    xhr.send(form);
  });
}

/** New name for new code. */
export const uploadMedia = uploadToCloudinary;
