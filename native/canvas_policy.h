#pragma once
#include <limits>
#include <utility>
namespace sunshine_android {
inline int even_extent(int value) {
    if(value<=0 || value%2==0)return value;
    return value==std::numeric_limits<int>::max()?value-1:value+1;
}
inline std::pair<int,int> even_canvas(int width,int height) {
    return {even_extent(width),even_extent(height)};
}
// Default streams use the host's actual pixels. Fullscreen streams keep each
// client's requested aspect while the host display is fitted to the owner.
inline std::pair<int,int> stream_canvas(int width,int height,int source_width,int source_height,bool source_canvas) {
    if(source_canvas && source_width>0 && source_height>0)
        return even_canvas(source_width,source_height);
    return even_canvas(width,height);
}
// Keep the negotiated pixel budget; follow the display's current orientation.
inline std::pair<int,int> oriented_canvas(int width,int height,int source_width,int source_height,bool follow) {
    if(!follow||source_width<=0||source_height<=0||source_width==source_height||width==height)
        return even_canvas(width,height);
    return (width>height)==(source_width>source_height)?even_canvas(width,height):even_canvas(height,width);
}
}
