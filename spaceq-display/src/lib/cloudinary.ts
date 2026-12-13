import { auth } from './firebase';

export interface UploadResult {
  url: string;
  bytes: number;
}

/**
 * Uploads a file straight from the browser to Cloudflare R2.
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

/** New name for new code. */
export const uploadMedia = uploadToCloudinary;
