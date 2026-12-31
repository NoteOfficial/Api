import os
import sys
import unittest

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "../../main/python")))

import media_images  # noqa: E402
import downloader  # noqa: E402


class MediaImagesExtractorTests(unittest.TestCase):
    def test_instagram_carousel_and_dedupe(self):
        sample = '''
        <html><head><title>IG Carousel Test</title></head><body>
        <script>
        {"display_resources":[
            {"src":"https:\\/\\/scontent.cdninstagram.com\\/v\\/img1.jpg?stp=640","config_width":640,"config_height":640},
            {"src":"https:\\/\\/scontent.cdninstagram.com\\/v\\/img1.jpg?stp=1080","config_width":1080,"config_height":1080},
            {"src":"https:\\/\\/scontent.cdninstagram.com\\/v\\/img2.jpg?stp=1080","config_width":1080,"config_height":1080}
        ]}
        </script>
        </body></html>
        '''
        title, items = media_images.parse_instagram_html(sample, "https://www.instagram.com/p/DhU9f3Pilq-/")
        self.assertEqual(title, "IG Carousel Test")
        self.assertEqual(len(items), 2)
        self.assertEqual(items[0]["width"], 1080)
        self.assertIn("stp=1080", items[0]["url"])

    def test_tiktok_photo_mode_slideshow_and_audio(self):
        sample = '''
        <html><head><title>TikTok Slides</title></head><body>
        <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
        {
          "__DEFAULT_SCOPE__": {
            "webapp.video-detail": {
              "itemInfo": {
                "itemStruct": {
                  "desc": "Sunset Slides",
                  "imagePost": {
                    "images": [
                      {"imageWidth": 1080, "imageHeight": 1920, "imageURL": {"urlList": ["https://p16.tiktokcdn.com/slide1.jpeg"]}},
                      {"imageWidth": 1080, "imageHeight": 1920, "imageURL": {"urlList": ["https://p16.tiktokcdn.com/slide2.jpeg"]}}
                    ]
                  },
                  "music": {"playUrl": "https://sf16.tiktokcdn.com/music/bg.mp3"}
                }
              }
            }
          }
        }
        </script>
        </body></html>
        '''
        title, items, audio_url = media_images.parse_tiktok_html(sample, "https://www.tiktok.com/@user/photo/123")
        self.assertEqual(title, "Sunset Slides")
        self.assertEqual(len(items), 2)
        self.assertEqual(items[0]["label"], "Slide 1 HD")
        self.assertEqual(audio_url, "https://sf16.tiktokcdn.com/music/bg.mp3")

    def test_facebook_og_image_and_login_wall_detection(self):
        public_html = '''
        <html><head>
        <meta property="og:title" content="Public FB Photo"/>
        <meta property="og:image" content="https://scontent.xx.fbcdn.net/v/photo123.jpg?oh=abc&amp;oe=xyz"/>
        </head></html>
        '''
        title, items, login_wall = media_images.parse_facebook_html(public_html, "https://www.facebook.com/share/p/1ENB4VynJd/")
        self.assertFalse(login_wall)
        self.assertEqual(len(items), 1)
        self.assertEqual(title, "Public FB Photo")
        self.assertIn("oh=abc&oe=xyz", items[0]["url"])

        private_html = "<html><body>You must log in to Facebook to continue.</body></html>"
        _, items2, login_wall2 = media_images.parse_facebook_html(private_html, "https://www.facebook.com/share/p/priv")
        self.assertEqual(len(items2), 0)
        self.assertTrue(login_wall2)

    def test_youtube_id_and_thumbnails(self):
        self.assertEqual(media_images.extract_youtube_id("https://youtu.be/dQw4w9WgXcQ"), "dQw4w9WgXcQ")
        self.assertEqual(media_images.extract_youtube_id("https://www.youtube.com/shorts/dQw4w9WgXcQ"), "dQw4w9WgXcQ")
        thumbs = media_images.parse_youtube_thumbnails("dQw4w9WgXcQ", verify_head=False)
        self.assertEqual(len(thumbs), 3)
        self.assertTrue(all(t["isThumbnail"] for t in thumbs))

    def test_downloader_maps_no_video_in_post_to_format_unavailable(self):
        mapped = downloader.map_error_code("[Instagram] DhU9f3Pilq-: There is no video in this post")
        self.assertEqual(mapped["errorCode"], downloader.ERROR_FORMAT_UNAVAILABLE)

    def test_generic_gallery_picks_highest_srcset(self):
        html = '''
        <html><head><title>Gallery</title></head><body>
        <img srcset="https://cdn.example.com/a-sm.jpg 400w, https://cdn.example.com/a-lg.jpg 1600w" />
        <img src="https://cdn.example.com/sprite_icon.png" />
        </body></html>
        '''
        _, items = media_images.parse_generic_gallery_html(html, "https://example.com/post")
        self.assertEqual(len(items), 1)
        self.assertIn("a-lg.jpg", items[0]["url"])

    def test_load_cookies_accepts_headerless_netscape_and_httponly(self):
        import os
        import tempfile

        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as fh:
            fh.write(".facebook.com\tTRUE\t/\tTRUE\t1999999999\tc_user\t123456\n")
            fh.write("#HttpOnly_.facebook.com\tTRUE\t/\tTRUE\t1999999999\txs\tabc_secret\n")
            path = fh.name
        try:
            jar = media_images._load_cookies(path)
            self.assertIsNotNone(jar)
            names = {c.name for c in jar}
            self.assertEqual(names, {"c_user", "xs"})
        finally:
            os.unlink(path)


if __name__ == "__main__":
    unittest.main()
