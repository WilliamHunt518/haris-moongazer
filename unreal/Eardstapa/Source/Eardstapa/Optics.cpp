#include "Optics.h"

#include "Dom/JsonObject.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"

FOptics FOptics::Read(const TSharedPtr<FJsonObject>* Block)
{
	FOptics Read;
	const TPair<const TCHAR*, float*> All[] = { { TEXT("noise"), &Read.Noise }, { TEXT("blur"), &Read.Blur }, { TEXT("distortion"), &Read.Distortion },
		{ TEXT("vignette"), &Read.Vignette }, { TEXT("exposure"), &Read.Exposure } };
	for (const auto& [Name, Value] : All)
	{
		FParse::Value(FCommandLine::Get(), *(FString(TEXT("-")) + Name + TEXT("=")), *Value);
		double Said;
		if (Block && (*Block)->TryGetNumberField(FStringView(Name), Said))
		{
			*Value = Said;
		}
		*Value = FMath::Clamp(*Value, 0.f, 1.f);
	}
	return Read;
}

FVector2D FOptics::Through(const FVector2D& Point, double Aspect) const
{
	// The material looks up S = C (1 + k r^2) / (1 + k) for the point C of the picture, from the middle, r being 1 at the corners.
	// This is the other way round, step by step
	const FVector2D From = Point - FVector2D(0.5);
	FVector2D To = From;
	for (int32 I = 0; I < 6; ++I)
	{
		const double R2 = (FMath::Square(To.X * Aspect) + FMath::Square(To.Y)) / (0.25 * (Aspect * Aspect + 1));
		To = From * (1 + Bend()) / (1 + Bend() * FMath::Min(R2, 4.0));
	}
	return To + FVector2D(0.5);
}

void FOptics::Put(UMaterialInstanceDynamic* On, const FShot& Shot) const
{
	const double Dark = Shot.Style == EStyle::Thermal || Shot.Style == EStyle::ThermalBlack ? 0.2 : Shot.Dark; // heat is as bright at night
	// Ahead, right and up, as the camera has it
	const FQuat Camera = Shot.Way.Quaternion();
	const FVector Moved = Camera.UnrotateVector(Shot.Going) * Open(Dark), Turned = Camera.UnrotateVector(Shot.Spin) * (UE_DOUBLE_PI / 180) * Open(Dark);
	On->SetVectorParameterValue(TEXT("Moved"), FLinearColor(Moved.X, Moved.Y, Moved.Z));
	On->SetVectorParameterValue(TEXT("Turned"), FLinearColor(Turned.X, Turned.Y, Turned.Z));
	On->SetVectorParameterValue(TEXT("Lens"), FLinearColor(FMath::Tan(FMath::DegreesToRadians(Shot.Field / 2)), Shot.Aspect, Bend(), Vignette));
	On->SetVectorParameterValue(TEXT("Grain"), FLinearColor(Shot.bLive ? 0 : Noise, Dark, Shot.Seed));
	On->SetVectorParameterValue(TEXT("Mode"), FLinearColor(static_cast<float>(Shot.Style), Shot.Near, Shot.bHeat));
	// From the first row to the last a sensor takes a fiftieth of a second, so what moves sideways leans
	On->SetScalarParameterValue(TEXT("Rolls"), Shot.bLive && Open(Dark) > 1e-4 ? 0.02 / Open(Dark) : 0);
}
